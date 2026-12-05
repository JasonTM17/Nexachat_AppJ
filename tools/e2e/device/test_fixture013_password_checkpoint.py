"""Regression: API36 can expose raw EditText text while pixels are masked."""
import unittest
from xml.etree.ElementTree import Element
from types import SimpleNamespace
from unittest.mock import patch
try:
    from . import fixture013_semantics as semantics
    from .adb_ui import Node
except ImportError:
    import fixture013_semantics as semantics
    from adb_ui import Node

FIXTURE_VALUE = "synthetic-fixture-only"

def field(text, password="true", focus="true", field_id="passwordInput"):
    return Node(Element("node", {
        "text": text, "password": password, "focused": focus,
        "resource-id": "com.nexachat.debug:id/" + field_id,
        "class": "android.widget.EditText", "bounds": "[0,0][20,20]",
    }))

class PasswordCheckpointTest(unittest.TestCase):
    def test_real_wrapper_accepts_raw_password_with_secure_attribute(self):
        current = field("")
        class UI:
            def tap_node(self, node): pass
            def type_text(self, value): current.attrs["text"] = value
        ui = UI()
        driver = SimpleNamespace(ui_nodes=lambda *_a, **_kw: [current],
                                 node_by_id=lambda *_a: current,
                                 check=lambda ok,msg: self.assertTrue(ok,msg),
                                 fill_login_field=lambda *_a: None)
        sj = SimpleNamespace(_assert_device_account_an=lambda *_a: None)
        ctx = {"row": SimpleNamespace(id="auth-login"), "reset_app_data": True,
               "helpers": [None,None,driver], "device": ui}
        observed = []
        def check(_pacer, name, predicate):
            self.assertTrue(predicate(), name)
            observed.append(name)
        with patch.object(semantics, "observe", check):
            with semantics.observe_auth_journey(sj, ctx, None):
                driver.fill_login_field(ui, "passwordInput", FIXTURE_VALUE)
        self.assertEqual(observed, ["04-password-focused", "05-password-masked"])

    def test_raw_representation_is_valid_input_not_visual_proof(self):
        self.assertTrue(semantics.password_input_entered(field(FIXTURE_VALUE), FIXTURE_VALUE))

    def test_exact_mask_representation(self):
        self.assertTrue(semantics.password_input_entered(field("•" * len(FIXTURE_VALUE)), FIXTURE_VALUE))

    def test_wrong_blank_unfocused_or_non_password_rejected(self):
        for node in (None, field(""), field("Password"), field("wrong"),
                     field("•" * (len(FIXTURE_VALUE)-1)), field(FIXTURE_VALUE, password="false"),
                     field(FIXTURE_VALUE, focus="false")):
            with self.subTest(node=type(node).__name__):
                self.assertFalse(semantics.password_input_entered(node, FIXTURE_VALUE))

    def test_description_redacts_password_regardless_of_accessibility_mask(self):
        for password, rid in (("true", "passwordInput"), ("false", "passwordInput"),
                               ("true", "other")):
            with self.subTest(password=password, rid=rid):
                n = field(FIXTURE_VALUE, password=password, field_id=rid)
                self.assertNotIn(FIXTURE_VALUE, n.describe())
                self.assertIn("[REDACTED]", n.describe())
                self.assertEqual(n.text, FIXTURE_VALUE) # oracle remains usable

    def test_normal_node_description_is_unchanged(self):
        self.assertIn("normal-text", field("normal-text", password="false", field_id="phoneInput").describe())

if __name__ == "__main__":
    unittest.main()
