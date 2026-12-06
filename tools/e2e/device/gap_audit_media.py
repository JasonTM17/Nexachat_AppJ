"""Run the real document-picker upload path, in addition to the existing REST oracle."""
from dataclasses import replace
import time
import uuid
from pathlib import Path
import stable_journeys as sj


def picker_nodes(context, component, predicate, seconds=20):
    """Require currently visible nodes owned by the exact resumed picker."""
    package = component.split("/", 1)[0]
    deadline = time.monotonic() + seconds
    while time.monotonic() < deadline:
        try:
            nodes = sj._ui_nodes(context)
        except Exception:
            nodes = []
        for node in nodes:
            if node.attrs.get("package") == package and node.box and predicate(node):
                return node
        time.sleep(0.5)
    return None


def document_round_trip(context):
    driver = sj._import_media_driver()
    api, _, patch = context["helpers"]
    ui, adb, recorder = context["device"], context["adb"], context["client"]
    an, binh, conversation_id, an_id, _ = sj._seed_pair(context)
    chi = sj._actor_session(api, recorder, api.USER_B["phone"])
    fixture = replace(driver.build_fixture("pdf"), filename="nexa-audit-" + uuid.uuid4().hex[:12] + ".pdf")
    row_dir = Path(context["row_dir"])
    pushed = sj._media_push_fixture(context, fixture)
    selected = None
    result = {"fixture": fixture.describe(), "pick_completed": False,
              "peer_received": False, "scope": "actual UI selection then app-driven upload, no REST send"}
    try:
        # Existing slice returns to the inbox after its own independent assertions.
        target = patch.named_conversation_row(sj._ui_nodes(context), "Binh")
        if target is None:
            raise sj.EnvironmentFailure("media fixture conversation missing from inbox")
        ui.tap_node(target)
        ui.tap_node(sj._wait_ui_node(context, lambda n: sj._rid_ends(n, "attachButton"),
                                    "document attach control missing"))
        ui.tap_node(sj._wait_ui_node(context, lambda n: sj._rid_ends(n, "pickDocumentRow"),
                                    "document picker action missing"))
        component = sj._media_picker_launch(context, "document")
        if "documentsui" not in component.split("/")[0]:
            raise sj.ProductFailure("document action launched a non-document picker")
        result["picker_component"] = component
        exact = lambda n: n.text.strip() == fixture.filename or n.desc.strip() == fixture.filename
        node = picker_nodes(context, component, exact, seconds=12)
        if node is None:
            roots = picker_nodes(context, component,
                                 lambda n: n.desc in ("Show roots", "Open navigation drawer"))
            if roots is not None:
                ui.tap_node(roots)
                downloads = picker_nodes(context, component, lambda n: n.text == "Downloads")
                if downloads is not None:
                    ui.tap_node(downloads)
                    node = picker_nodes(context, component, exact)
        if node is None:
            ui.screenshot(str(row_dir / "document-picker-unresolved.png"))
            raise sj.CapabilityBlocked("exact PDF was pushed and hash-checked, but system picker did not expose its selectable UI node")
        ui.screenshot(str(row_dir / "document-picker-visible-fixture.png"))
        ui.tap_node(node)
        # OpenMultipleDocuments may require a confirmation after selection.
        confirm = picker_nodes(context, component, lambda n: n.text in ("Open", "Select") and n.clickable,
                               seconds=4)
        if confirm is not None:
            ui.tap_node(confirm)
        sj._wait_ui_node(context, lambda n: sj._rid_ends(n, "attachButton"),
                         "app did not return after selecting the PDF", timeout=30)
        result["pick_completed"] = True
        selected = sj._history_wait(recorder, binh["accessToken"], conversation_id,
            lambda item: (item.get("type") == "FILE" and str(item.get("senderId")) == an_id
                          and any(a.get("originalName") == fixture.filename for a in item.get("attachments") or [])),
            "selected document never reached peer history through the app's upload/send path", timeout=60)
        attachment = next(a for a in selected["attachments"] if a.get("originalName") == fixture.filename)
        if attachment.get("mimeType") != fixture.mime_type or attachment.get("sizeBytes") != fixture.size:
            raise sj.ProductFailure("app-uploaded document metadata differs from fixture")
        try:
            for who in (an, binh):
                driver._attachment_bytes(recorder, who["accessToken"], fixture, attachment["id"], "app document")
            ranges = driver.range_slices(recorder, binh["accessToken"], attachment["url"], fixture)
            refused = driver.non_member_refusal(recorder, chi["accessToken"], attachment["id"], attachment["url"])
        except driver.MediaProductError as exc:
            raise sj.ProductFailure(str(exc)) from exc
        result.update(peer_received=True, owner_and_peer_bytes_match=True, ranges=ranges,
                      non_member_refused=refused)
        ui.screenshot(str(row_dir / "document-sent.png"))
    finally:
        if selected:
            problem = driver.soft_delete_message(recorder, an["accessToken"], conversation_id, selected["id"])
            if problem:
                context.setdefault("cleanup_errors", []).append("UI document cleanup: " + problem)
        driver.remove_device_file(adb, pushed["remote_path"])
        sj._write_json(row_dir / "document-picker-round-trip.json", result)
        # Return to the inbox even if picker traversal was blocked; don't
        # conceal a failed product assertion with a second UI failure.
        try:
            ui.key("KEYCODE_BACK")
            ui.key("KEYCODE_BACK")
        except Exception:
            pass


def run_row(row, context):
    if row.id != "media":
        return sj.run_registered_row(row, context)
    try:
        return sj.run_registered_row(row, context)
    except sj.CapabilityBlocked:
        # The original row deliberately blocks after all REST assertions.
        # Preserve that evidence and try the real app/OS document flow once.
        document_round_trip(context)
        if context.get("cleanup_errors"):
            raise sj.HarnessError("UI document cleanup failed")
        raise sj.CapabilityBlocked(
            "REST media oracle and actual document pick/upload/peer byte checks proven; "
            "photo-picker selection, image compression and hardware voice/playback remain unverified")
