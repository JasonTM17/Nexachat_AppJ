package com.nexachat.feature.bot.owner;


import com.nexachat.feature.bot.owner.model.BotCommandsEditorRules;
import com.nexachat.feature.bot.owner.ui.BotManageFragment;
import com.nexachat.feature.bot.owner.dto.FreshBotCredentialDto;
import com.nexachat.feature.bot.owner.model.FreshTokenEvent;
import com.nexachat.feature.bot.owner.repository.MyBotsRepository;
import com.nexachat.feature.bot.owner.viewmodel.MyBotsViewModel;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos;
import com.nexachat.feature.bot.owner.support.TokenWindowGuard;
import com.nexachat.feature.bot.owner.model.WebhookSecretDraft;
import com.nexachat.feature.bot.owner.support.WebhookSecretEditorGuard;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.Nullable;
import androidx.arch.core.executor.testing.InstantTaskExecutorRule;
import com.nexachat.R;
import com.nexachat.feature.bot.owner.model.BotCommandsEditorRules.FieldError;
import com.nexachat.feature.bot.owner.model.BotCommandsEditorRules.Row;
import com.nexachat.feature.bot.owner.ui.BotManageFragment.ActionOutcome;
import com.nexachat.feature.bot.owner.ui.BotManageFragment.Confirmation;
import com.nexachat.feature.bot.owner.ui.BotManageFragment.Controller;
import com.nexachat.feature.bot.owner.ui.BotManageFragment.SecretEditorSession;
import com.nexachat.feature.bot.owner.ui.BotManageFragment.Tab;
import com.nexachat.feature.bot.owner.viewmodel.MyBotsViewModel.DeliveryDraft;
import com.nexachat.feature.bot.owner.viewmodel.MyBotsViewModel.Mutation;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CommandDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CommandRequest;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CommandsDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CommandsRequest;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.CreateBotRequest;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.DeliveryDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.OwnerBotDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.OwnerBotPageDto;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.PatchBotRequest;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.WebhookRequest;
import com.nexachat.feature.bot.owner.api.MyBotsApi;
import com.nexachat.feature.bot.owner.dto.OwnerBotDtos.WebhookTestResultDto;
import com.nexachat.feature.bot.owner.repository.RetrofitMyBotsRepository;
import com.squareup.moshi.Moshi;
import java.lang.reflect.Proxy;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.ResponseBody;
import okio.Timeout;
import retrofit2.Call;
import retrofit2.Response;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.Executor;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.Rule;
import org.junit.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

public final class BotOwnerUiActionsTest {
    @Rule public final InstantTaskExecutorRule taskExecutor = new InstantTaskExecutorRule();

    private static final String BOT_A = "11111111-1111-4111-8111-111111111111";
    private static final String OTHER_ID = "22222222-2222-4222-8222-222222222222";
    private static final String WEBHOOK_URL = "https://bot.example.com/hook";
    private static final String ANDROID = "http://schemas.android.com/apk/res/android";
    private static final String APP = "http://schemas.android.com/apk/res-auto";

    @Test public void currentConfirmedStateAndProfileSaveUseActualApi() {
        Fixture f = loadedDetail();
        assertEquals(Tab.PROFILE, f.controller.currentTab());
        assertEquals(BOT_A, f.state().getConfirmed().getId());
        assertEquals("help", f.state().getCommandsDraft().get(0).command());
        assertEquals(" [topic]", f.state().getCommandsDraft().get(0).usageSuffix());
        assertEquals("POLLING", f.state().getDeliveryDraft().getMode());

        int before = f.repo.total();
        assertTrue(f.controller.onProfileChanged("Renamed Bot", "New description", false));
        assertEquals("draft edits never issue network calls", before, f.repo.total());
        assertTrue(f.controller.isDirty());

        ActionOutcome outcome = f.controller.saveProfile();
        assertTrue(outcome.started());
        assertEquals(1, f.repo.updates.size());
        UpdateCall call = f.repo.updates.get(0);
        assertEquals(BOT_A, call.botId);
        assertEquals("Renamed Bot", call.request.getDisplayName());
        assertEquals("New description", call.request.getDescription());
        assertEquals(Boolean.FALSE, call.request.getEnabled());
        assertEquals(Mutation.UPDATE_PROFILE, f.state().getPendingMutation());
        f.sync();

        call.success(botAWith("Renamed Bot", "New description", false, polling()));
        f.sync();
        assertEquals(Mutation.UPDATE_PROFILE.name(), "UPDATE_PROFILE");
        assertNull(f.state().getPendingMutation());
        assertEquals("Renamed Bot", f.state().getConfirmed().getDisplayName());
        assertEquals(R.string.bot_owner_profile_saved, f.controller.messageRes());
        assertFalse(f.controller.messageIsError());
        assertFalse(f.controller.isDirty());
    }

    @Test public void pendingMutationBlocksConflictingActions() {
        Fixture f = loadedDetail();
        assertTrue(f.controller.onProfileChanged("Renamed", "Desc", true));
        assertTrue(f.controller.saveProfile().started());
        assertEquals(1, f.repo.updates.size());

        assertTrue(f.controller.saveProfile().blocked());
        assertTrue(f.controller.saveCommands().blocked());
        assertTrue(f.controller.saveDelivery().blocked());
        assertTrue(f.controller.requestRotateToken().blocked());
        assertTrue(f.controller.requestRevokeToken().blocked());
        assertTrue(f.controller.requestDeleteBot().blocked());
        assertFalse(f.controller.addCommand());
        assertFalse(f.controller.removeCommand(0));
        assertEquals(1, f.repo.updates.size());
        assertTrue(f.repo.commandCalls.isEmpty());
        assertTrue(f.repo.rotates.isEmpty());
        assertTrue(f.repo.revokes.isEmpty());
        assertTrue(f.repo.deletes.isEmpty());
        assertTrue(f.repo.putWebhooks.isEmpty());
    }

    @Test public void destructiveTokenAndDeleteActionsRequireConfirmation() {
        Fixture f = loadedDetail();
        ActionOutcome rotate = f.controller.requestRotateToken();
        assertEquals(Confirmation.ROTATE_TOKEN, rotate.confirmation());
        assertTrue(f.repo.rotates.isEmpty());
        assertTrue(f.controller.confirmRotateToken().started());
        f.sync();
        assertEquals(1, f.repo.rotates.size());
        RotateCall rotateCall = f.repo.rotates.get(0);
        assertEquals(BOT_A, rotateCall.botId);
        assertNotNull(rotateCall.idempotencyKey);
        FreshBotCredentialDto credential = new FreshBotCredentialDto(
                botAWithCredentialActive(true), "new_secret_token", 2L);
        rotateCall.success(credential);
        f.sync();
        assertNotNull(f.tokenEvent);
        assertEquals("new_secret_token",
                new String(f.tokenEvent.take(f.tokenScope)));
        assertTrue(f.tokenEvent.isCleared());
        assertNull(f.state().getPendingMutation());
        assertEquals(0, f.controller.messageRes());
        assertEquals("rotate token is shown once through receipt sink, not plain UI",
                1, f.receipts);

        ActionOutcome revoke = f.controller.requestRevokeToken();
        assertEquals(Confirmation.REVOKE_TOKEN, revoke.confirmation());
        assertTrue(f.repo.revokes.isEmpty());
        assertTrue(f.controller.confirmRevokeToken().started());
        f.sync();
        f.repo.revokes.get(0).success(botAWithCredentialActive(false));
        f.sync();
        assertFalse(f.state().getConfirmed().isCredentialActive());
        assertFalse(f.controller.consumeNavigateBack());

        ActionOutcome delete = f.controller.requestDeleteBot();
        assertEquals(Confirmation.DELETE_BOT, delete.confirmation());
        assertTrue(f.repo.deletes.isEmpty());
        assertTrue(f.controller.confirmDeleteBot().started());
        f.sync();
        f.repo.deletes.get(0).success();
        f.sync();
        assertTrue(f.controller.consumeNavigateBack());
        assertNull(f.state().getConfirmed());
    }

    @Test public void emptyCommandsRequireConfirmationAndOrderedFullSave() {
        Fixture f = loadedDetail();
        assertTrue(f.controller.onCommandsChanged(List.of()));
        ActionOutcome empty = f.controller.saveCommands();
        assertEquals(Confirmation.EMPTY_COMMANDS, empty.confirmation());
        assertTrue(f.repo.commandCalls.isEmpty());

        assertTrue(f.controller.confirmEmptyCommands().started());
        f.sync();
        assertEquals(1, f.repo.commandCalls.size());
        CommandsCall emptyCall = f.repo.commandCalls.get(0);
        assertNotNull(emptyCall.request.getCommands());
        assertTrue(emptyCall.request.getCommands().isEmpty());
        emptyCall.success(new CommandsDto(List.of(), 2L));
        f.sync();
        assertEquals(R.string.bot_owner_commands_saved, f.controller.messageRes());
        assertTrue(f.state().getConfirmed().getCommands().isEmpty());

        List<Row> ordered = List.of(new Row("beta", "Beta command", null),
                new Row("alpha", "Alpha command", " [extra]"));
        assertTrue(f.controller.onCommandsChanged(ordered));
        assertTrue(f.controller.saveCommands().started());
        f.sync();
        assertEquals(2, f.repo.commandCalls.size());
        CommandsRequest sent = f.repo.commandCalls.get(1).request;
        assertEquals(2, sent.getCommands().size());
        assertEquals("beta", sent.getCommands().get(0).getCommand());
        assertEquals("alpha", sent.getCommands().get(1).getCommand());
        assertEquals(" [extra]", sent.getCommands().get(1).getUsageSuffix());
        f.repo.commandCalls.get(1).success(new CommandsDto(
                List.of(new CommandDto("beta", "Beta command", "/beta@" + "mybot"),
                        new CommandDto("alpha", "Alpha command", "/alpha@mybot [extra]")),
                3L));
        f.sync();
        assertEquals("beta", f.state().getCommandsDraft().get(0).command());
    }

    @Test public void commandRemoveRestoreAndFieldPathErrorsAreAtomic() {
        Fixture f = loadedDetail();
        assertEquals(1, f.state().getCommandsDraft().size());
        assertTrue(f.controller.removeCommand(0));
        assertTrue(f.state().getCommandsDraft().isEmpty());
        assertEquals(1, f.controller.removedRows().size());
        assertTrue(f.controller.restoreLastRemoved());
        assertEquals(1, f.state().getCommandsDraft().size());
        assertTrue(f.controller.removedRows().isEmpty());

        List<Row> invalid = List.of(new Row("ok", "Valid", null),
                new Row("bad name", "", null));
        assertTrue(f.controller.onCommandsChanged(invalid));
        ActionOutcome outcome = f.controller.saveCommands();
        assertFalse(outcome.started());
        assertTrue(outcome.blocked());
        assertEquals("commands[1].command", outcome.field());
        assertTrue(f.repo.commandCalls.isEmpty());
        List<FieldError> errors = f.state().getCommandErrors();
        assertNotNull(errors);
        assertTrue(errors.stream().anyMatch(e ->
                "commands[1].command".equals(e.field()) && "invalid".equals(e.code())));
        assertTrue(errors.stream().anyMatch(e ->
                "commands[1].description".equals(e.field()) && "required".equals(e.code())));
        FieldError duplicate = new FieldError("commands[0].command", "duplicate", 0);
        assertEquals(R.string.bot_owner_command_duplicate,
                Controller.commandErrorRes(duplicate));
        assertEquals(R.string.bot_owner_validation_failed,
                Controller.commandErrorRes(new FieldError("commands[0].command", "invalid", 0)));

        List<Row> max = new ArrayList<>();
        for (int i = 0; i < BotCommandsEditorRules.MAX_COMMANDS; i++) {
            max.add(new Row("cmd" + i, "Description " + i, null));
        }
        assertTrue(f.controller.onCommandsChanged(max));
        assertFalse("cannot exceed 100 rows", f.controller.addCommand());
        assertEquals(100, f.state().getCommandsDraft().size());
    }

    @Test public void failedSecretSavePreservesNonSecretDraftAndRequiresReentry() {
        Fixture f = loadedDetail();
        f.controller.selectTab(Tab.DELIVERY);
        assertTrue(f.controller.onDeliveryModeChanged(MyBotsViewModel.MODE_WEBHOOK));
        assertTrue(f.controller.onDeliveryUrlChanged(WEBHOOK_URL));
        assertTrue(f.controller.onDeliveryActionChanged(WebhookSecretDraft.Action.REPLACE));
        assertTrue(f.secret.openCalled);
        assertFalse(f.controller.onDeliverySecretChanged("bad secret!"));
        assertTrue(f.controller.onDeliverySecretChanged("first_secret_1"));
        ActionOutcome outcome = f.controller.saveDelivery();
        assertTrue(outcome.started());
        assertEquals(1, f.repo.putWebhooks.size());
        f.sync();
        PutWebhookCall call = f.repo.putWebhooks.get(0);
        assertEquals("first_secret_1", call.request.getSecretToken());
        assertEquals(OwnerBotDtos.SECRET_ACTION_REPLACE, call.request.getSecretAction());
        assertFalse("draft buffer scrubbed at explicit build", f.secret.hasSecret());

        call.fail(MyBotsRepository.Failure.offline(false));
        f.sync();
        assertEquals(R.string.bot_owner_save_error, f.controller.messageRes());
        assertTrue(f.controller.messageIsError());
        assertFalse(f.secret.isActive());
        assertEquals(1, f.secret.failedCount);
        DeliveryDraft draft = f.state().getDeliveryDraft();
        assertEquals(MyBotsViewModel.MODE_WEBHOOK, draft.getMode());
        assertEquals(WEBHOOK_URL, draft.getUrl());
        assertEquals(MyBotsViewModel.SECRET_ACTION_REPLACE, draft.getSecretAction());
        assertEquals("confirmed polling remains separate from draft",
                MyBotsViewModel.MODE_POLLING, f.state().getConfirmed().getDelivery().getMode());
        assertFalse("stored secret is never refilled", f.secret.hasSecret());

        ActionOutcome retry = f.controller.saveDelivery();
        assertTrue(retry.blocked());
        assertEquals("secretToken", retry.field());
        assertEquals("REPLACE requires re-entering the secret", 1, f.repo.putWebhooks.size());
    }

    @Test public void clearSecretAndDropPendingRequireConfirmation() {
        Fixture f = loadedDetail(botConfigured());
        f.controller.selectTab(Tab.DELIVERY);
        assertTrue(f.controller.onDeliveryActionChanged(WebhookSecretDraft.Action.CLEAR));
        assertTrue(f.controller.onDropPendingChanged(true));
        ActionOutcome clearOutcome = f.controller.saveDelivery();
        assertEquals(Confirmation.CLEAR_SECRET, clearOutcome.confirmation());
        assertTrue(f.repo.putWebhooks.isEmpty());

        ActionOutcome dropOutcome = f.controller.confirmDelivery(Confirmation.CLEAR_SECRET);
        assertEquals(Confirmation.DROP_PENDING, dropOutcome.confirmation());
        assertTrue(f.repo.putWebhooks.isEmpty());

        ActionOutcome started = f.controller.confirmDelivery(Confirmation.DROP_PENDING);
        assertTrue(started.started());
        f.sync();
        assertEquals(1, f.repo.putWebhooks.size());
        PutWebhookCall call = f.repo.putWebhooks.get(0);
        assertEquals(OwnerBotDtos.SECRET_ACTION_CLEAR, call.request.getSecretAction());
        assertNull(call.request.getSecretToken());
        assertEquals(Boolean.TRUE, call.request.getDropPendingUpdates());
        call.success(webhook(false, 4L));
        f.sync();
        assertEquals(R.string.bot_delivery_saved, f.controller.messageRes());
        assertFalse(f.secret.isActive());
        assertEquals(1, f.secret.successCount);
        assertFalse(f.state().getDeliveryDraft().isDropPendingUpdates());
    }

    @Test public void pollingSaveConfirmsDropOnlyAndUsesDeleteWebhookOnce() {
        Fixture f = loadedDetail(botConfigured());
        f.controller.selectTab(Tab.DELIVERY);
        assertTrue(f.controller.onDeliveryModeChanged(MyBotsViewModel.MODE_POLLING));
        assertTrue(f.controller.onDropPendingChanged(true));
        ActionOutcome outcome = f.controller.saveDelivery();
        assertEquals(Confirmation.DROP_PENDING, outcome.confirmation());
        assertTrue(f.repo.deleteWebhooks.isEmpty());
        assertTrue(f.repo.putWebhooks.isEmpty());
        f.controller.cancelConfirmation();
        assertTrue("cancelled confirmation keeps queue and issues no call",
                f.repo.deleteWebhooks.isEmpty());

        assertEquals(Confirmation.DROP_PENDING, f.controller.saveDelivery().confirmation());
        assertTrue(f.controller.confirmDelivery(Confirmation.DROP_PENDING).started());
        f.sync();
        assertEquals(1, f.repo.deleteWebhooks.size());
        assertEquals(true, f.repo.deleteWebhooks.get(0).dropPendingUpdates);
        assertTrue(f.repo.putWebhooks.isEmpty());
        f.repo.deleteWebhooks.get(0).success(polling());
        f.sync();
        assertEquals(R.string.bot_delivery_saved, f.controller.messageRes());
    }

    @Test public void dirtyBackRequiresDiscardConfirmationWithoutAutoSave() {
        Fixture f = loadedDetail();
        assertFalse(f.controller.requestBack().requiresConfirmation());
        assertTrue(f.controller.onProfileChanged("Other", "Desc", true));
        assertTrue(f.controller.requestBack().requiresConfirmation());
        f.controller.discardChanges();
        assertFalse(f.controller.requestBack().requiresConfirmation());
        assertFalse(f.controller.isDirty());
        assertEquals("My Bot", f.state().getProfileDraft().getDisplayName());
        assertTrue(f.repo.updates.isEmpty());
        assertTrue(f.repo.commandCalls.isEmpty());
        assertTrue(f.repo.putWebhooks.isEmpty());

        assertTrue(f.controller.onDeliveryUrlChanged("https://draft.example/hook"));
        assertTrue(f.controller.requestBack().requiresConfirmation());
        f.controller.discardChanges();
        assertFalse(f.controller.isDirty());
    }

    @Test public void recoveryUncertainBlocksActionsUntilRefreshAndShowsExactCopy() {
        Fixture f = loadedDetail();
        ActionOutcome rotate = f.controller.requestRotateToken();
        assertEquals(Confirmation.ROTATE_TOKEN, rotate.confirmation());
        assertTrue(f.controller.confirmRotateToken().started());
        f.sync();
        f.repo.rotates.get(0).fail(MyBotsRepository.Failure.offline(true));
        f.sync();
        assertTrue(f.state().isMutationUncertain());
        assertTrue(f.controller.recoveryRequired());
        assertEquals(R.string.bot_token_uncertain, f.controller.messageRes());
        assertTrue(f.controller.messageIsError());
        assertTrue(f.controller.requestRotateToken().blocked());
        assertTrue(f.controller.requestRevokeToken().blocked());
        assertTrue(f.controller.saveProfile().blocked());
        assertTrue(f.controller.saveCommands().blocked());
        assertTrue(f.controller.saveDelivery().blocked());

        assertTrue(f.vm.refreshBot());
        f.repo.gets.get(1).success(botA());
        f.sync();
        assertFalse(f.state().isMutationUncertain());
        assertFalse(f.controller.recoveryRequired());
        assertEquals(Confirmation.REVOKE_TOKEN,
                f.controller.requestRevokeToken().confirmation());
    }

    @Test public void deliveryStatusAndSafeCopyNeverExposeRawServerText() {
        assertEquals(R.string.bot_delivery_conflict,
                Controller.failureMessageRes(MyBotsRepository.Failure.local(
                        MyBotsRepository.Failure.Kind.CONFLICT, 409,
                        "BOT_DELIVERY_CHANGED", "mode"), Mutation.PUT_WEBHOOK));
        assertEquals(R.string.bot_delivery_service_unavailable,
                Controller.failureMessageRes(MyBotsRepository.Failure.local(
                        MyBotsRepository.Failure.Kind.SERVICE_UNAVAILABLE, 503,
                        "BOT_WEBHOOK_KEY_MISSING", "mode"), Mutation.PUT_WEBHOOK));
        assertEquals(R.string.bot_delivery_url_error,
                Controller.failureMessageRes(MyBotsRepository.Failure.local(
                        MyBotsRepository.Failure.Kind.VALIDATION, 400,
                        "VALIDATION_FAILED", "url"), Mutation.PUT_WEBHOOK));
        assertEquals(R.string.bot_owner_validation_failed,
                Controller.failureMessageRes(MyBotsRepository.Failure.local(
                        MyBotsRepository.Failure.Kind.VALIDATION, 400,
                        "VALIDATION_FAILED", "secretToken"), Mutation.PUT_WEBHOOK));
        assertEquals(R.string.bot_delivery_conflict,
                Controller.deliveryStatusErrorRes(MyBotsRepository.Failure.local(
                        MyBotsRepository.Failure.Kind.CONFLICT, 409,
                        "BOT_WEBHOOK_ACTIVE", "mode")));
        assertEquals(R.string.bot_delivery_error,
                Controller.deliveryStatusErrorRes(MyBotsRepository.Failure.offline(false)));
        assertEquals(0, Controller.safeLastErrorRes(null));
        assertEquals(R.string.bot_delivery_error_timeout, Controller.safeLastErrorRes("TIMEOUT"));
        assertEquals(R.string.bot_delivery_error_dns, Controller.safeLastErrorRes("DNS_FAILED"));
        assertEquals(R.string.bot_delivery_error_tls, Controller.safeLastErrorRes("TLS_FAILED"));
        assertEquals(R.string.bot_delivery_error_redirect, Controller.safeLastErrorRes("REDIRECT_BLOCKED"));
        assertEquals(R.string.bot_delivery_error_rate_limited, Controller.safeLastErrorRes("RATE_LIMITED"));
        assertEquals(R.string.bot_delivery_error_non_public, Controller.safeLastErrorRes("NON_PUBLIC_ADDRESS"));
        assertEquals(R.string.bot_delivery_error_http, Controller.safeLastErrorRes("HTTP_502"));
        assertEquals(R.string.bot_delivery_error_secret_unavailable, Controller.safeLastErrorRes("SECRET_UNAVAILABLE"));
        assertEquals(R.string.bot_delivery_error_connect, Controller.safeLastErrorRes("CONNECT_FAILED"));
        assertEquals(R.string.bot_delivery_error, Controller.safeLastErrorRes("RAW_UNKNOWN_DETAIL"));
        assertEquals(R.string.bot_delivery_mode_polling,
                Controller.confirmedModeRes(MyBotsViewModel.MODE_POLLING));
        assertEquals(R.string.bot_delivery_mode_webhook,
                Controller.confirmedModeRes(MyBotsViewModel.MODE_WEBHOOK));
        assertNull(Controller.formatTime(null));
        assertNull(Controller.formatTime("not-a-timestamp"));
        assertTrue(Controller.isLocallyValidHttpsUrl(WEBHOOK_URL));
        assertFalse(Controller.isLocallyValidHttpsUrl("http://bot.example.com/hook"));
        assertFalse(Controller.isLocallyValidHttpsUrl("https://bot.example.com/hook\nx"));
    }

    @Test public void guardSeamAcquiresOnDeliveryEntryAndCleansOnFailureBackgroundSession() {
        TokenWindowGuard windowGuard = new TokenWindowGuard();
        FakeGuardWindow window = new FakeGuardWindow();
        FakeGuardEditor editor = new FakeGuardEditor(window, windowGuard);
        FakeGuardContainer container = new FakeGuardContainer();
        WebhookSecretEditorGuard guard = new WebhookSecretEditorGuard(
                windowGuard, window, editor, container);
        BotManageFragment.GuardSecretSession session =
                new BotManageFragment.GuardSecretSession(guard);
        Fixture f = loadedDetail(botA(), session);

        f.controller.selectTab(Tab.DELIVERY);
        assertTrue("reachable delivery editor opens the guard session", session.isActive());
        assertEquals(1, windowGuard.activeLeases(window));
        assertTrue((window.flags & TokenWindowGuard.FLAG_SECURE) != 0);
        assertEquals("secure lease exists before the first secret field bind",
                TokenWindowGuard.FLAG_SECURE, editor.flagsAtFirstBind
                        & TokenWindowGuard.FLAG_SECURE);
        assertEquals(1, editor.leasesAtFirstBind);
        assertFalse(editor.saveEnabled);
        assertFalse(editor.saveFromParent);

        assertTrue(f.controller.onDeliveryModeChanged(MyBotsViewModel.MODE_WEBHOOK));
        assertTrue(f.controller.onDeliveryUrlChanged(WEBHOOK_URL));
        assertTrue(f.controller.onDeliveryActionChanged(WebhookSecretDraft.Action.REPLACE));
        assertTrue(f.controller.onDeliverySecretChanged("guard_secret_1"));
        editor.text = "guard_secret_1";
        assertTrue(f.controller.saveDelivery().started());
        f.sync();
        assertEquals(1, f.repo.putWebhooks.size());
        f.repo.putWebhooks.get(0).fail(MyBotsRepository.Failure.offline(false));
        f.sync();
        assertFalse("failure closes and releases the guard", session.isActive());
        assertEquals(0, windowGuard.activeLeases(window));
        assertEquals(0, window.flags);
        assertTrue("failure clears editor text", editor.text.isEmpty());
        assertEquals("failure preserves non-secret URL", WEBHOOK_URL,
                f.state().getDeliveryDraft().getUrl());
        assertEquals("failure preserves non-secret mode", MyBotsViewModel.MODE_WEBHOOK,
                f.state().getDeliveryDraft().getMode());
        ActionOutcome retry = f.controller.saveDelivery();
        assertTrue("REPLACE requires re-entry after guard failure", retry.blocked());
        assertEquals("secretToken", retry.field());

        assertTrue(f.controller.ensureDeliverySession());
        assertEquals(1, windowGuard.activeLeases(window));
        assertTrue(f.controller.onDeliverySecretChanged("bg_secret_1"));
        editor.text = "bg_secret_1";
        f.controller.onBackground();
        assertFalse("background closes the guard", session.isActive());
        assertEquals(0, windowGuard.activeLeases(window));
        assertTrue(editor.text.isEmpty());

        f.controller.onResume();
        assertTrue("resume on delivery tab reopens a fresh guard", session.isActive());
        assertEquals(1, windowGuard.activeLeases(window));
        assertTrue(f.controller.onDeliverySecretChanged("session_secret_1"));
        editor.text = "session_secret_1";
        f.session.change(2L, true);
        f.sync();
        assertFalse("session invalidation closes the guard", session.isActive());
        assertEquals(0, windowGuard.activeLeases(window));
        assertTrue("session cleanup clears editor text", editor.text.isEmpty());
        assertTrue(f.state().getBots().isEmpty());
        assertNull(f.state().getConfirmed());
    }

    @Test public void sourceAndLayoutContractEnforceUuidNavAndSecretFlags() throws Exception {
        Document nav = parse("src/main/res/navigation/nav_main.xml");
        Element manage = byAndroidId(nav, "botManageFragment");
        assertNotNull("real botManageFragment destination", manage);
        assertEquals("com.nexachat.feature.bot.owner.ui.BotManageFragment",
                manage.getAttributeNS(ANDROID, "name"));
        NodeList argumentNodes = manage.getElementsByTagName("argument");
        assertEquals("UUID-only argument", 1, argumentNodes.getLength());
        Element botIdArg = (Element) argumentNodes.item(0);
        assertEquals("botId", botIdArg.getAttributeNS(ANDROID, "name"));
        assertEquals("string", botIdArg.getAttributeNS(APP, "argType"));

        Document manageLayout = parse("src/main/res/layout/fragment_bot_manage.xml");
        Element tabs = byAndroidId(manageLayout, "botManageTabs");
        assertNotNull(tabs);
        assertEquals("@dimen/min_touch_target",
                tabs.getAttributeNS(ANDROID, "minHeight"));
        List<Element> tabItems = new ArrayList<>();
        NodeList allTags = manageLayout.getElementsByTagName("*");
        for (int i = 0; i < allTags.getLength(); i++) {
            Element element = (Element) allTags.item(i);
            if (element.getTagName().endsWith("TabItem")) tabItems.add(element);
        }
        assertEquals(3, tabItems.size());
        String[] tabTexts = {"@string/bot_owner_tab_profile",
                "@string/bot_owner_tab_commands", "@string/bot_owner_tab_delivery"};
        for (int i = 0; i < 3; i++) {
            assertEquals(tabTexts[i], tabItems.get(i).getAttributeNS(ANDROID, "text"));
        }
        assertNotNull(byAndroidId(manageLayout, "botManageScroll"));
        assertNotNull(byAndroidId(manageLayout, "botManageSaveButton"));
        assertNotNull(byAndroidId(manageLayout, "botOwnerProfileView"));
        assertNotNull(byAndroidId(manageLayout, "botOwnerCommandsView"));
        assertNotNull(byAndroidId(manageLayout, "botOwnerDeliveryView"));

        Document profileLayout = parse("src/main/res/layout/view_bot_owner_profile.xml");
        Element username = byAndroidId(profileLayout, "botProfileUsernameInput");
        assertEquals("false", username.getAttributeNS(ANDROID, "enabled"));
        assertEquals("false", username.getAttributeNS(ANDROID, "focusable"));
        assertNotNull(byAndroidId(profileLayout, "botProfileRotateToken"));
        assertNotNull(byAndroidId(profileLayout, "botProfileRevokeToken"));
        assertNotNull(byAndroidId(profileLayout, "botProfileDeleteBot"));

        Document commandsLayout = parse("src/main/res/layout/view_bot_owner_commands.xml");
        assertNotNull(byAndroidId(commandsLayout, "botCommandsList"));
        assertNotNull(byAndroidId(commandsLayout, "botCommandsAddButton"));
        assertNotNull(byAndroidId(commandsLayout, "botCommandsRestoreButton"));
        Document itemLayout = parse("src/main/res/layout/item_bot_command_editor.xml");
        assertNotNull(byAndroidId(itemLayout, "botCommandNameInput"));
        assertNotNull(byAndroidId(itemLayout, "botCommandDescriptionInput"));
        assertNotNull(byAndroidId(itemLayout, "botCommandUsageInput"));
        assertNotNull(byAndroidId(itemLayout, "botCommandRemoveButton"));

        Document deliveryLayout = parse("src/main/res/layout/view_bot_owner_delivery.xml");
        assertNotNull(byAndroidId(deliveryLayout, "botDeliveryModePolling"));
        assertNotNull(byAndroidId(deliveryLayout, "botDeliveryModeWebhook"));
        assertNotNull(byAndroidId(deliveryLayout, "botDeliveryUrlInput"));
        assertNotNull(byAndroidId(deliveryLayout, "botDeliverySecretKeep"));
        assertNotNull(byAndroidId(deliveryLayout, "botDeliverySecretReplace"));
        assertNotNull(byAndroidId(deliveryLayout, "botDeliverySecretClear"));
        assertNotNull(byAndroidId(deliveryLayout, "botDeliveryDropPending"));
        assertNotNull(byAndroidId(deliveryLayout, "botDeliveryRefreshButton"));
        Element secretLayout = byAndroidId(deliveryLayout, "botDeliverySecretLayout");
        assertEquals("noExcludeDescendants",
                secretLayout.getAttributeNS(ANDROID, "importantForAutofill"));
        Element secretInput = byAndroidId(deliveryLayout, "botDeliverySecretInput");
        assertEquals("false", secretInput.getAttributeNS(ANDROID, "saveEnabled"));
        assertEquals("false", secretInput.getAttributeNS(ANDROID, "freezesText"));
        assertEquals("noExcludeDescendants",
                secretInput.getAttributeNS(ANDROID, "importantForAutofill"));
        String inputType = secretInput.getAttributeNS(ANDROID, "inputType");
        assertTrue(inputType.contains("textPassword"));
        assertTrue(inputType.contains("textNoSuggestions"));
        assertEquals("flagNoPersonalizedLearning",
                secretInput.getAttributeNS(ANDROID, "imeOptions"));

        for (Document layout : new Document[]{manageLayout, profileLayout, commandsLayout,
                itemLayout, deliveryLayout}) {
            NodeList views = layout.getElementsByTagName("*");
            for (int i = 0; i < views.getLength(); i++) {
                Element view = (Element) views.item(i);
                for (String attr : new String[]{"text", "hint"}) {
                    String value = view.getAttributeNS(ANDROID, attr);
                    if (!value.isEmpty()) {
                        assertTrue("layout copy must use resources: " + value,
                                value.startsWith("@string/"));
                    }
                }
            }
        }

        String source = combinedOwnerUiSource();
        assertTrue(source.contains("UUID.fromString"));
        assertTrue(source.contains("TokenWindowGuard"));
        assertTrue(source.contains("WebhookSecretDraft"));
        assertTrue(source.contains("setSaveEnabled(false)"));
        assertTrue(source.contains("setFreezesText(false)"));
        assertTrue(source.contains("setSaveFromParentEnabled(false)"));
        assertTrue(source.contains("IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS"));
        assertTrue(source.contains("TYPE_TEXT_VARIATION_PASSWORD"));
        assertTrue(source.contains("TYPE_TEXT_FLAG_NO_SUGGESTIONS"));
        assertTrue(source.contains("IME_FLAG_NO_PERSONALIZED_LEARNING"));
        assertTrue(source.contains("R.string.bot_owner_discard_title"));
        assertTrue(source.contains("R.string.bot_owner_delete_confirm"));
        assertTrue(source.contains("R.string.bot_owner_commands_clear_confirm"));
        assertTrue(source.contains("R.string.bot_delivery_secret_clear_confirm"));
        assertTrue(source.contains("R.string.bot_delivery_drop_pending_confirm"));
        assertTrue(source.contains("R.string.bot_token_rotate_confirm"));
        assertTrue(source.contains("R.string.bot_token_revoke_confirm"));
        assertTrue(source.contains("R.string.bot_owner_save_profile"));
        assertTrue(source.contains("R.string.bot_owner_save_commands"));
        assertTrue(source.contains("R.string.bot_owner_save_delivery"));
        assertFalse("no raw Throwable message rendering", source.contains("getMessage()"));
        assertFalse("no token logging", source.contains("android.util.Log"));
        assertFalse("no token announcement Snackbar/Toast", source.contains("Snackbar"));
        assertFalse(source.contains("Toast."));
        assertFalse("no token reveal control", source.toLowerCase(Locale.ROOT)
                .contains("revealtoken"));

        Document en = parse("src/main/res/values/strings.xml");
        Document vi = parse("src/main/res/values-vi/strings.xml");
        String[] required = {
                "bot_owner_tab_profile", "bot_owner_tab_commands", "bot_owner_tab_delivery",
                "bot_owner_save_profile", "bot_owner_save_commands", "bot_owner_save_delivery",
                "bot_owner_command_add", "bot_owner_command_remove",
                "bot_owner_command_usage_suffix", "bot_owner_command_restore",
                "bot_owner_commands_empty", "bot_owner_command_helper",
                "bot_owner_validation_failed", "bot_owner_command_duplicate",
                "bot_owner_loading_detail", "bot_owner_load_error", "bot_owner_save_error",
                "bot_owner_bot_unavailable", "bot_owner_profile_saved",
                "bot_owner_commands_saved", "bot_owner_delete", "bot_owner_delete_confirm",
                "bot_owner_commands_clear_confirm", "bot_owner_discard_title",
                "bot_owner_discard_keep", "bot_owner_discard_confirm",
                "bot_owner_username_helper", "bot_owner_field_username",
                "bot_owner_field_name", "bot_owner_field_description",
                "bot_token_active", "bot_token_revoked", "bot_token_rotate",
                "bot_token_revoke", "bot_token_rotate_confirm", "bot_token_revoke_confirm",
                "bot_token_uncertain",
                "bot_delivery_mode_polling", "bot_delivery_mode_webhook",
                "bot_delivery_mode_helper", "bot_delivery_url_label",
                "bot_delivery_url_helper", "bot_delivery_secret_keep",
                "bot_delivery_secret_replace", "bot_delivery_secret_clear",
                "bot_delivery_secret_configured", "bot_delivery_secret_not_configured",
                "bot_delivery_secret_first_helper", "bot_delivery_secret_clear_confirm",
                "bot_delivery_drop_pending", "bot_delivery_drop_pending_confirm",
                "bot_delivery_pending_updates", "bot_delivery_in_flight",
                "bot_delivery_last_success", "bot_delivery_last_error",
                "bot_delivery_next_retry", "bot_delivery_not_yet",
                "bot_delivery_refresh", "bot_delivery_retry",
                "bot_delivery_keep_settings", "bot_delivery_conflict",
                "bot_delivery_url_error", "bot_delivery_error",
                "bot_delivery_service_unavailable", "bot_delivery_loading_status",
                "bot_delivery_saved", "bot_enable", "bot_close",
                "bot_error_rate_limit", "bot_error_session", "cd_back"};
        for (String key : required) {
            assertNotNull("EN missing " + key, findString(en, key));
            assertNotNull("VI missing " + key, findString(vi, key));
        }
    }

    private static Document parse(String relative) throws Exception {
        for (String prefix : new String[]{"", "android/app/", "app/"}) {
            Path path = Path.of(prefix + relative);
            if (Files.isRegularFile(path)) {
                DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
                factory.setNamespaceAware(true);
                return factory.newDocumentBuilder().parse(path.toFile());
            }
        }
        throw new AssertionError("Could not locate " + relative);
    }

    private static String readOptionalSource(String relative) throws Exception {
        for (String prefix : new String[]{"", "android/app/", "app/"}) {
            Path path = Path.of(prefix + relative);
            if (Files.isRegularFile(path)) {
                return new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
            }
        }
        return "";
    }

    private static String combinedOwnerUiSource() throws Exception {
        return readOptionalSource(
                "src/main/java/com/nexachat/feature/bot/owner/ui/BotManageFragment.java")
                + readOptionalSource(
                "src/main/java/com/nexachat/feature/bot/owner/support/WebhookSecretEditorGuard.java")
                + readOptionalSource(
                "src/main/java/com/nexachat/feature/bot/owner/adapter/BotCommandEditorAdapter.java");
    }

    private static Element byAndroidId(Document doc, String id) {
        NodeList nodes = doc.getElementsByTagName("*");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element element = (Element) nodes.item(i);
            if (element.getAttributeNS(ANDROID, "id").endsWith("/" + id)) return element;
        }
        return null;
    }

    private static Element findString(Document doc, String name) {
        NodeList nodes = doc.getElementsByTagName("string");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element item = (Element) nodes.item(i);
            if (name.equals(item.getAttribute("name"))) return item;
        }
        return null;
    }

    private static final class FakeGuardWindow implements TokenWindowGuard.SecureWindow {
        int flags;

        @Override public int getFlags() { return flags; }

        @Override public void setFlags(int flags) { this.flags = flags; }
    }

    private static final class FakeGuardEditor implements WebhookSecretEditorGuard.EditorPort {
        final FakeGuardWindow window;
        final TokenWindowGuard guard;
        boolean saveEnabled = true;
        boolean saveFromParent = true;
        boolean configured;
        int flagsAtFirstBind = -1;
        int leasesAtFirstBind = -1;
        String text = "";

        FakeGuardEditor(FakeGuardWindow window, TokenWindowGuard guard) {
            this.window = window;
            this.guard = guard;
        }

        private void firstBind() {
            if (configured) return;
            configured = true;
            flagsAtFirstBind = window.getFlags();
            leasesAtFirstBind = guard.activeLeases(window);
        }

        @Override public void setSaveEnabled(boolean enabled) {
            firstBind();
            saveEnabled = enabled;
        }
        @Override public void setFreezesText(boolean freezesText) { firstBind(); }
        @Override public void setSaveFromParentEnabled(boolean enabled) {
            firstBind();
            saveFromParent = enabled;
        }
        @Override public void setImportantForAutofill(int mode) { firstBind(); }
        @Override public void setAutofillHints(String[] hints) { firstBind(); }
        @Override public void setInputType(int inputType) { firstBind(); }
        @Override public void setImeOptions(int imeOptions) { firstBind(); }
        @Override public void clearText() {
            firstBind();
            text = "";
        }
        @Override public void clearFocus() { firstBind(); }
    }

    private static final class FakeGuardContainer
            implements WebhookSecretEditorGuard.ContainerPort {
        @Override public void setSaveFromParentEnabled(boolean enabled) { }
        @Override public void setImportantForAutofill(int mode) { }
    }

    // ------------------------------------------------------------- fixtures

    private static final class Fixture {
        final FakeRepository repo = new FakeRepository();
        final FakeSession session = new FakeSession();
        final MyBotsViewModel vm;
        @Nullable final FakeSecretEditor secret;
        final BotManageFragment.SecretEditorSession secretSession;
        final Controller controller;
        FreshTokenEvent tokenEvent;
        FreshTokenEvent.Scope tokenScope;
        int receipts;

        Fixture() {
            this(new FakeSecretEditor());
        }

        Fixture(BotManageFragment.SecretEditorSession secretSession) {
            this.secret = secretSession instanceof FakeSecretEditor fake ? fake : null;
            this.secretSession = secretSession;
            vm = new MyBotsViewModel(repo, session, Runnable::run);
            controller = new Controller(vm, secretSession, (event, scope) -> {
                receipts++;
                tokenEvent = event;
                tokenScope = scope;
            });
        }

        MyBotsViewModel.State state() { return vm.getCurrentState(); }

        void sync() { controller.update(vm.getCurrentState()); }
    }

    private static Fixture loadedDetail() {
        return loadedDetail(botA());
    }

    private static Fixture loadedDetail(OwnerBotDto detail) {
        return loadedDetail(detail, new FakeSecretEditor());
    }

    private static Fixture loadedDetail(OwnerBotDto detail,
                                        BotManageFragment.SecretEditorSession secretSession) {
        Fixture f = new Fixture(secretSession);
        f.controller.update(f.state());
        f.repo.lists.get(0).success(new OwnerBotPageDto(List.of(detail), null));
        f.sync();
        assertTrue(f.controller.openBot(BOT_A));
        f.repo.gets.get(0).success(detail);
        f.sync();
        assertNotNull(f.state().getConfirmed());
        return f;
    }

    private static OwnerBotDto botA() {
        return botAWith("My Bot", "Bot description", true, polling());
    }

    private static OwnerBotDto botConfigured() {
        return botAWith("My Bot", "Bot description", true, webhook(true, 1L));
    }

    private static OwnerBotDto botAWith(String name, String description, boolean enabled,
                                        DeliveryDto delivery) {
        return botAWithCredential(name, description, enabled, delivery, true);
    }

    private static OwnerBotDto botAWithCredentialActive(boolean active) {
        return botAWithCredential("My Bot", "Bot description", true, polling(), active);
    }

    private static OwnerBotDto botAWithCredential(String name, String description,
                                                  boolean enabled, DeliveryDto delivery,
                                                  boolean credentialActive) {
        return new OwnerBotDto(BOT_A, "mybot", name, description, enabled,
                List.of(new CommandDto("help", "Show help", "/help@mybot [topic]")),
                1L, credentialActive, 1L, "2026-01-01T00:00:00Z", delivery);
    }

    private static DeliveryDto polling() {
        return new DeliveryDto("POLLING", null, false, 0L, 0L,
                null, null, null, null, 1L);
    }

    private static DeliveryDto webhook(boolean configured, long generation) {
        return new DeliveryDto("WEBHOOK", WEBHOOK_URL, configured, 3L, 1L,
                "2026-01-01T00:00:00Z", null, null, null, generation);
    }

    private static final class FakeSession implements MyBotsViewModel.SessionSource {
        MyBotsViewModel.SessionStamp stamp = new MyBotsViewModel.SessionStamp(1L, true);
        MyBotsViewModel.SessionListener listener;

        @Override public MyBotsRepository.Cancellable subscribe(
                MyBotsViewModel.SessionListener listener) {
            this.listener = listener;
            listener.onSession(stamp);
            return () -> this.listener = null;
        }

        @Override public synchronized boolean runIfCurrent(
                MyBotsViewModel.SessionStamp expected, Runnable action) {
            if (!stamp.equals(expected)) return false;
            action.run();
            return true;
        }

        synchronized void change(long epoch, boolean active) {
            stamp = new MyBotsViewModel.SessionStamp(epoch, active);
            if (listener != null) listener.onSession(stamp);
        }
    }

    private static final class FakeSecretEditor implements SecretEditorSession {
        boolean active;
        boolean openCalled;
        int failedCount;
        int successCount;
        CloseReason lastClose;
        WebhookSecretDraft draft;

        @Override public boolean isActive() { return active; }

        @Override public boolean open(boolean secretConfigured,
                                      WebhookSecretDraft.Action initialAction) {
            openCalled = true;
            active = true;
            draft = new WebhookSecretDraft(secretConfigured);
            if (initialAction == WebhookSecretDraft.Action.KEEP) draft.chooseKeep();
            if (initialAction == WebhookSecretDraft.Action.REPLACE) draft.chooseReplace();
            if (initialAction == WebhookSecretDraft.Action.CLEAR) draft.chooseClear();
            return true;
        }

        @Override public WebhookSecretDraft.Action action() {
            return active && draft != null ? draft.getAction() : null;
        }

        @Override public boolean hasSecret() {
            return active && draft != null && draft.hasSecret();
        }

        @Override public boolean chooseAction(WebhookSecretDraft.Action action) {
            if (!active || draft == null) return false;
            return switch (action) {
                case KEEP -> draft.chooseKeep();
                case REPLACE -> draft.chooseReplace();
                case CLEAR -> draft.chooseClear();
            };
        }

        @Override public boolean setSecret(CharSequence value) {
            return active && draft != null && draft.setSecret(value);
        }

        @Override public WebhookRequest buildRequest(String url, boolean dropPendingUpdates) {
            return active && draft != null ? draft.buildRequest(url, dropPendingUpdates) : null;
        }

        @Override public void onSaveSucceeded(boolean secretConfigured) {
            if (draft != null) draft.onSaveSucceeded(secretConfigured);
            successCount++;
            active = false;
            draft = null;
        }

        @Override public void onSaveFailed(MyBotsRepository.Failure failure) {
            if (draft != null) draft.onSaveFailed(failure);
            failedCount++;
            active = false;
            draft = null;
        }

        @Override public void close(CloseReason reason) {
            lastClose = reason;
            if (draft != null) {
                switch (reason) {
                    case SESSION -> draft.onSessionChanged();
                    case DESTROY -> draft.onDestroy();
                    case FAILURE -> draft.onSaveFailed(null);
                    default -> draft.onBackground();
                }
            }
            active = false;
            draft = null;
        }
    }

    private abstract static class FakeCall implements MyBotsRepository.Cancellable {
        boolean cancelled;
        @Override public void cancel() { cancelled = true; }
    }

    private static final class ListCall extends FakeCall {
        final MyBotsRepository.Callback<OwnerBotPageDto> callback;
        ListCall(MyBotsRepository.Callback<OwnerBotPageDto> callback) {
            this.callback = callback;
        }
        void success(OwnerBotPageDto page) { callback.onSuccess(page); }
    }

    private static final class CreateCall extends FakeCall {
        final MyBotsRepository.Callback<FreshBotCredentialDto> callback;
        CreateCall(MyBotsRepository.Callback<FreshBotCredentialDto> callback) {
            this.callback = callback;
        }
    }

    private static final class GetCall extends FakeCall {
        final String botId;
        final MyBotsRepository.Callback<OwnerBotDto> callback;
        GetCall(String botId, MyBotsRepository.Callback<OwnerBotDto> callback) {
            this.botId = botId;
            this.callback = callback;
        }
        void success(OwnerBotDto bot) { callback.onSuccess(bot); }
    }

    private static final class UpdateCall extends FakeCall {
        final String botId;
        final PatchBotRequest request;
        final MyBotsRepository.Callback<OwnerBotDto> callback;
        UpdateCall(String botId, PatchBotRequest request,
                   MyBotsRepository.Callback<OwnerBotDto> callback) {
            this.botId = botId;
            this.request = request;
            this.callback = callback;
        }
        void success(OwnerBotDto bot) { callback.onSuccess(bot); }
        void fail(MyBotsRepository.Failure failure) { callback.onFailure(failure); }
    }

    private static final class CommandsCall extends FakeCall {
        final String botId;
        final CommandsRequest request;
        final MyBotsRepository.Callback<CommandsDto> callback;
        CommandsCall(String botId, CommandsRequest request,
                     MyBotsRepository.Callback<CommandsDto> callback) {
            this.botId = botId;
            this.request = request;
            this.callback = callback;
        }
        void success(CommandsDto commands) { callback.onSuccess(commands); }
        void fail(MyBotsRepository.Failure failure) { callback.onFailure(failure); }
    }

    private static final class RotateCall extends FakeCall {
        final String botId;
        final String idempotencyKey;
        final MyBotsRepository.Callback<FreshBotCredentialDto> callback;
        RotateCall(String botId, String idempotencyKey,
                   MyBotsRepository.Callback<FreshBotCredentialDto> callback) {
            this.botId = botId;
            this.idempotencyKey = idempotencyKey;
            this.callback = callback;
        }
        void success(FreshBotCredentialDto credential) { callback.onSuccess(credential); }
        void fail(MyBotsRepository.Failure failure) { callback.onFailure(failure); }
    }

    private static final class RevokeCall extends FakeCall {
        final String botId;
        final MyBotsRepository.Callback<OwnerBotDto> callback;
        RevokeCall(String botId, MyBotsRepository.Callback<OwnerBotDto> callback) {
            this.botId = botId;
            this.callback = callback;
        }
        void success(OwnerBotDto bot) { callback.onSuccess(bot); }
        void fail(MyBotsRepository.Failure failure) { callback.onFailure(failure); }
    }

    private static final class DeleteCall extends FakeCall {
        final String botId;
        final MyBotsRepository.CompletionCallback callback;
        DeleteCall(String botId, MyBotsRepository.CompletionCallback callback) {
            this.botId = botId;
            this.callback = callback;
        }
        void success() { callback.onSuccess(); }
        void fail(MyBotsRepository.Failure failure) { callback.onFailure(failure); }
    }

    private static final class PutWebhookCall extends FakeCall {
        final String botId;
        final WebhookRequest request;
        final MyBotsRepository.Callback<DeliveryDto> callback;
        PutWebhookCall(String botId, WebhookRequest request,
                       MyBotsRepository.Callback<DeliveryDto> callback) {
            this.botId = botId;
            this.request = request;
            this.callback = callback;
        }
        void success(DeliveryDto delivery) { callback.onSuccess(delivery); }
        void fail(MyBotsRepository.Failure failure) { callback.onFailure(failure); }
    }

    private static final class DeleteWebhookCall extends FakeCall {
        final String botId;
        final boolean dropPendingUpdates;
        final MyBotsRepository.Callback<DeliveryDto> callback;
        DeleteWebhookCall(String botId, boolean dropPendingUpdates,
                          MyBotsRepository.Callback<DeliveryDto> callback) {
            this.botId = botId;
            this.dropPendingUpdates = dropPendingUpdates;
            this.callback = callback;
        }
        void success(DeliveryDto delivery) { callback.onSuccess(delivery); }
        void fail(MyBotsRepository.Failure failure) { callback.onFailure(failure); }
    }

    private static final class DeliveryCall extends FakeCall {
        final String botId;
        final MyBotsRepository.Callback<DeliveryDto> callback;
        DeliveryCall(String botId, MyBotsRepository.Callback<DeliveryDto> callback) {
            this.botId = botId;
            this.callback = callback;
        }
    }

    @Test public void blankDisplayNameAndCommandDescriptionAreRejectedLocally() {
        assertFalse(OwnerBotDtos.isValidDisplayName("   "));
        assertFalse(OwnerBotDtos.isValidDisplayName("\t\n"));
        assertFalse(OwnerBotDtos.isValidCommandsRequest(new CommandsRequest(
                List.of(new CommandRequest("ping", "   ", null)))));
        BotCommandsEditorRules.Result result = BotCommandsEditorRules.validate(
                List.of(new Row("ping", "  \t ", null)));
        assertFalse(result.isValid());
        assertTrue(result.getErrors().stream().anyMatch(e ->
                "commands[0].description".equals(e.field()) && "required".equals(e.code())));
    }

    @Test public void webhookTestAndAdminDisabledDtoVerificationAndBounds() {
        WebhookTestResultDto ok = new WebhookTestResultDto(
                true, 200, null, 42L, "2026-01-01T00:00:00Z").verifiedCopy();
        assertNotNull(ok);
        assertTrue(ok.isReachable());
        assertEquals(200, ok.getStatusCode());
        assertEquals(42L, ok.getDurationMs());
        assertNull(ok.getErrorCode());

        WebhookTestResultDto fail = new WebhookTestResultDto(
                false, 502, "HTTP_502", 12L, "2026-01-01T00:00:00Z").verifiedCopy();
        assertNotNull(fail);
        assertFalse(fail.isReachable());
        assertEquals("HTTP_502", fail.getErrorCode());

        assertNull(new WebhookTestResultDto(null, 200, null, 1L, null).verifiedCopy());
        assertNull(new WebhookTestResultDto(true, null, null, 1L, null).verifiedCopy());
        assertNull(new WebhookTestResultDto(true, 200, null, null, null).verifiedCopy());
        assertNull(new WebhookTestResultDto(true, 200, null, -1L, null).verifiedCopy());

        OwnerBotDto defaulted = new OwnerBotDto(BOT_A, "mybot", "My Bot", "Desc", true,
                List.of(new CommandDto("help", "Help", "/help@mybot")),
                1L, true, 1L, "2026-01-01T00:00:00Z", polling(), null, null).verifiedCopy();
        assertNotNull(defaulted);
        assertFalse(defaulted.isAdminDisabled());
        assertNull(defaulted.getAdminDisabledReason());

        OwnerBotDto disabled = new OwnerBotDto(BOT_A, "mybot", "My Bot", "Desc", false,
                List.of(), 2L, true, 1L, "2026-01-01T00:00:00Z", polling(),
                Boolean.TRUE, "policy").verifiedCopy();
        assertNotNull(disabled);
        assertTrue(disabled.isAdminDisabled());
        assertEquals("policy", disabled.getAdminDisabledReason());
    }

    @Test public void retrofitTestWebhookMaps200And429And503AndMalformedWithoutUncertain() {
        Moshi moshi = new Moshi.Builder().build();
        @SuppressWarnings("unchecked")
        Call<WebhookTestResultDto>[] nextCall = new Call[1];
        MyBotsApi api = (MyBotsApi) Proxy.newProxyInstance(
                MyBotsApi.class.getClassLoader(),
                new Class<?>[]{MyBotsApi.class},
                (proxy, method, args) -> {
                    if ("testWebhook".equals(method.getName())) return nextCall[0];
                    throw new AssertionError("Unexpected API call: " + method.getName());
                });
        RetrofitMyBotsRepository repository = new RetrofitMyBotsRepository(api, moshi);

        List<WebhookTestResultDto> successes = new ArrayList<>();
        List<MyBotsRepository.Failure> failures = new ArrayList<>();
        MyBotsRepository.Callback<WebhookTestResultDto> cb = new MyBotsRepository.Callback<>() {
            @Override public void onSuccess(WebhookTestResultDto value) { successes.add(value); }
            @Override public void onFailure(MyBotsRepository.Failure failure) {
                failures.add(failure);
            }
        };

        // 200 valid
        nextCall[0] = StubCall.response(Response.success(
                new WebhookTestResultDto(true, 200, null, 18L, "2026-01-01T00:00:00Z")));
        repository.testWebhook(BOT_A, cb);
        assertEquals(1, successes.size());
        assertTrue(successes.get(0).isReachable());
        assertEquals(18L, successes.get(0).getDurationMs());

        // 429 rate limited
        nextCall[0] = StubCall.response(Response.error(429, ResponseBody.create(
                "{\"error\":{\"code\":\"RATE_LIMITED\",\"message\":\"slow\"}}",
                MediaType.get("application/json"))));
        repository.testWebhook(BOT_A, cb);
        assertEquals(1, failures.size());
        assertEquals(MyBotsRepository.Failure.Kind.RATE_LIMITED, failures.get(0).getKind());
        assertFalse(failures.get(0).isUncertain());

        // 503 unavailable
        nextCall[0] = StubCall.response(Response.error(503, ResponseBody.create(
                "{\"error\":{\"code\":\"BOT_WEBHOOK_KEY_MISSING\",\"message\":\"missing\"}}",
                MediaType.get("application/json"))));
        repository.testWebhook(BOT_A, cb);
        assertEquals(2, failures.size());
        assertEquals(MyBotsRepository.Failure.Kind.SERVICE_UNAVAILABLE, failures.get(1).getKind());
        assertFalse(failures.get(1).isUncertain());

        // 200 malformed / missing fields -> non-uncertain failure
        nextCall[0] = StubCall.response(Response.success(
                new WebhookTestResultDto(null, 200, null, 10L, null)));
        repository.testWebhook(BOT_A, cb);
        assertEquals(3, failures.size());
        assertFalse(failures.get(2).isUncertain());
    }

    @Test public void viewModelTestWebhookDropsStaleSessionAndBotCallbacksWithoutMutatingState() {
        Fixture f = loadedDetail(botConfigured());
        List<WebhookTestResultDto> results = new ArrayList<>();
        List<MyBotsRepository.Failure> errors = new ArrayList<>();
        MyBotsRepository.Callback<WebhookTestResultDto> cb = new MyBotsRepository.Callback<>() {
            @Override public void onSuccess(WebhookTestResultDto value) { results.add(value); }
            @Override public void onFailure(MyBotsRepository.Failure failure) {
                errors.add(failure);
            }
        };

        OwnerBotDto before = f.state().getConfirmed();
        f.vm.testWebhook(cb);
        assertEquals(1, f.repo.testWebhooks.size());
        f.repo.testWebhooks.get(0).success(new WebhookTestResultDto(
                true, 200, null, 33L, "2026-01-01T00:00:00Z"));
        assertEquals(1, results.size());
        assertEquals(before, f.state().getConfirmed());
        assertNull(f.state().getPendingMutation());
        assertFalse(f.state().isMutationUncertain());

        // Switching selected bot drops in-flight test callback.
        f.vm.testWebhook(cb);
        assertEquals(2, f.repo.testWebhooks.size());
        assertTrue(f.vm.selectBot(OTHER_ID));
        f.repo.testWebhooks.get(1).success(new WebhookTestResultDto(
                false, 500, "HTTP_500", 5L, "2026-01-01T00:00:00Z"));
        assertEquals("bot switch must drop stale ping result", 1, results.size());

        // Session change drops in-flight test callback.
        OwnerBotDto other = new OwnerBotDto(OTHER_ID, "other_bot", "Other", "Desc", true,
                List.of(), 1L, true, 1L, "2026-01-01T00:00:00Z", webhook(true, 1L));
        f.repo.gets.get(1).success(other);
        f.sync();
        f.vm.testWebhook(cb);
        assertEquals(3, f.repo.testWebhooks.size());
        f.session.change(2L, true);
        f.repo.testWebhooks.get(2).fail(MyBotsRepository.Failure.offline(false));
        assertTrue("session change must drop stale ping failure", errors.isEmpty());
    }

    @Test public void deliveryActionButtonsStackVerticallyForNarrowViewports() throws Exception {
        Document deliveryLayout = parse("src/main/res/layout/view_bot_owner_delivery.xml");
        for (String id : new String[]{"botDeliveryTestButton", "botDeliveryRefreshButton",
                "botDeliveryRetryButton"}) {
            Element btn = byAndroidId(deliveryLayout, id);
            assertNotNull(id + " missing", btn);
            assertEquals(id + " should be match_parent width",
                    "match_parent", btn.getAttributeNS(ANDROID, "layout_width"));
        }
    }

    private static final class StubCall<T> implements Call<T> {
        private final Response<T> response;
        private boolean executed;
        private boolean canceled;

        static <T> StubCall<T> response(Response<T> response) {
            return new StubCall<>(response);
        }

        private StubCall(Response<T> response) {
            this.response = response;
        }

        @Override public Response<T> execute() {
            executed = true;
            return response;
        }

        @Override public void enqueue(retrofit2.Callback<T> callback) {
            executed = true;
            if (!canceled) callback.onResponse(this, response);
        }

        @Override public boolean isExecuted() { return executed; }
        @Override public void cancel() { canceled = true; }
        @Override public boolean isCanceled() { return canceled; }
        @Override public Call<T> clone() { return new StubCall<>(response); }
        @Override public Request request() {
            return new Request.Builder().url("https://api.example.com/test").build();
        }
        @Override public Timeout timeout() { return Timeout.NONE; }
    }

    private static final class TestWebhookCall extends FakeCall {
        final String botId;
        final MyBotsRepository.Callback<WebhookTestResultDto> callback;
        TestWebhookCall(String botId, MyBotsRepository.Callback<WebhookTestResultDto> callback) {
            this.botId = botId;
            this.callback = callback;
        }
        void success(WebhookTestResultDto result) { callback.onSuccess(result); }
        void fail(MyBotsRepository.Failure failure) { callback.onFailure(failure); }
    }

    private static final class FakeRepository implements MyBotsRepository {
        final List<ListCall> lists = new ArrayList<>();
        final List<GetCall> gets = new ArrayList<>();
        final List<UpdateCall> updates = new ArrayList<>();
        final List<CommandsCall> commandCalls = new ArrayList<>();
        final List<RotateCall> rotates = new ArrayList<>();
        final List<RevokeCall> revokes = new ArrayList<>();
        final List<DeleteCall> deletes = new ArrayList<>();
        final List<PutWebhookCall> putWebhooks = new ArrayList<>();
        final List<DeleteWebhookCall> deleteWebhooks = new ArrayList<>();
        final List<DeliveryCall> deliveries = new ArrayList<>();
        final List<TestWebhookCall> testWebhooks = new ArrayList<>();

        int total() {
            return lists.size() + gets.size() + updates.size() + commandCalls.size()
                    + rotates.size() + revokes.size() + deletes.size()
                    + putWebhooks.size() + deleteWebhooks.size() + deliveries.size();
        }

        @Override public Cancellable listBots(int limit, String cursor,
                                              Callback<OwnerBotPageDto> callback) {
            ListCall call = new ListCall(callback);
            lists.add(call);
            return call;
        }

        @Override public Cancellable createBot(String idempotencyKey, CreateBotRequest request,
                                               Callback<FreshBotCredentialDto> callback) {
            return new CreateCall(callback);
        }

        @Override public Cancellable getBot(String botId, Callback<OwnerBotDto> callback) {
            GetCall call = new GetCall(botId, callback);
            gets.add(call);
            return call;
        }

        @Override public Cancellable updateBot(String botId, PatchBotRequest request,
                                               Callback<OwnerBotDto> callback) {
            UpdateCall call = new UpdateCall(botId, request, callback);
            updates.add(call);
            return call;
        }

        @Override public Cancellable replaceCommands(String botId, CommandsRequest request,
                                                      Callback<CommandsDto> callback) {
            CommandsCall call = new CommandsCall(botId, request, callback);
            commandCalls.add(call);
            return call;
        }

        @Override public Cancellable rotateToken(String botId, String idempotencyKey,
                                                  Callback<FreshBotCredentialDto> callback) {
            RotateCall call = new RotateCall(botId, idempotencyKey, callback);
            rotates.add(call);
            return call;
        }

        @Override public Cancellable revokeToken(String botId,
                                                  Callback<OwnerBotDto> callback) {
            RevokeCall call = new RevokeCall(botId, callback);
            revokes.add(call);
            return call;
        }

        @Override public Cancellable deleteBot(String botId, CompletionCallback callback) {
            DeleteCall call = new DeleteCall(botId, callback);
            deletes.add(call);
            return call;
        }

        @Override public Cancellable putWebhook(String botId, WebhookRequest request,
                                                Callback<DeliveryDto> callback) {
            PutWebhookCall call = new PutWebhookCall(botId, request, callback);
            putWebhooks.add(call);
            return call;
        }

        @Override public Cancellable deleteWebhook(String botId, boolean dropPendingUpdates,
                                                   Callback<DeliveryDto> callback) {
            DeleteWebhookCall call = new DeleteWebhookCall(botId, dropPendingUpdates, callback);
            deleteWebhooks.add(call);
            return call;
        }

        @Override public Cancellable getDelivery(String botId,
                                                 Callback<DeliveryDto> callback) {
            DeliveryCall call = new DeliveryCall(botId, callback);
            deliveries.add(call);
            return call;
        }

        @Override public Cancellable testWebhook(String botId,
                                                 Callback<WebhookTestResultDto> callback) {
            TestWebhookCall call = new TestWebhookCall(botId, callback);
            testWebhooks.add(call);
            return call;
        }
    }
}
