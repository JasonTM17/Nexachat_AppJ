import copy
import json
import shutil
import subprocess
import tempfile
import unittest
from pathlib import Path

from tools.e2e.device.parallel_cloud_audit import (
    API, MANIFEST, aggregate, apk_identity, choose_model, digest, plan_lanes,
    read, status_for, tests as expected_tests, validate_plan, video_proof, write, xml_proof
)


class ParallelAuditTests(unittest.TestCase):
    def setUp(self):
        self.manifest = read(MANIFEST)
        self.plan = dict(plan_lanes(self.manifest), commit="a"*40)
        self.ident = {"app.apk": "b"*64, "test.apk": "c"*64}

    def good_proofs(self):
        return [dict(lane=l["id"], commit=self.plan["commit"], apk_sha256=self.ident,
                     run_id="123", plan_sha256="d"*64, model="phone", api=API,
                     targets=l["targets"], passed=l["targets"], status="PASS",
                     complete_pass=True, gcloud_exit=0, evidence_copied=True,
                     video_ok=True, videos=[{"file": "video.mp4"}],
                     duration_seconds=dict.fromkeys(l["targets"], 1.5))
                for l in self.plan["lanes"]]

    def aggregate(self, proofs):
        return aggregate(self.plan, self.ident, proofs, "phone", "123", "d"*64)

    def test_balanced_initial_plan(self):
        self.assertEqual(self.plan["weight_unit"], "test_count")
        self.assertEqual([len(x["targets"]) for x in self.plan["lanes"]], [10,10,10])
        validate_plan(self.plan, self.manifest, "a"*40)

    def test_lpt_measured(self):
        weights = dict.fromkeys(expected_tests(self.manifest), 1)
        weights[next(iter(weights))] = 25
        plan = plan_lanes(self.manifest, weights)
        self.assertEqual(plan["weight_unit"], "seconds")
        self.assertEqual(max(l["weight"] for l in plan["lanes"]), 25)

    def test_no_partial_or_invalid_timings(self):
        for w in ({next(iter(expected_tests(self.manifest))): 7}, {"foo": float("nan")}, []):
            self.assertEqual(plan_lanes(self.manifest,w)["weight_unit"], "test_count")

    def test_plan_duplicate_and_revision_refused(self):
        plan = copy.deepcopy(self.plan)
        plan["lanes"][1]["targets"][0] = plan["lanes"][0]["targets"][0]
        with self.assertRaises(ValueError):
            validate_plan(plan,self.manifest,"a"*40)
        with self.assertRaises(ValueError):
            validate_plan(self.plan,self.manifest,"e"*40)

    def test_xml_result_and_duration(self):
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp)/"test_result_1.xml"
            p.write_text('<testsuites><testsuite><testcase classname="a.A" name="test" time="1.2"/></testsuite></testsuites>')
            x = xml_proof(["a.A#test"],Path(tmp))
            self.assertTrue(x["complete_pass"])
            self.assertEqual(x["duration_seconds"], {"a.A#test": 1.2})

    def test_xml_fail_closed(self):
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp)/"test_result_1.xml"
            for body in ('', '<testcase classname="b.B" name="test"/>',
                         '<testcase classname="a.A" name="test"><failure/></testcase>',
                         '<testcase classname="a.A" name="test"><skipped/></testcase>',
                         '<testcase classname="a.A" name="test"/>'*2):
                p.write_text(f'<testsuite>{body}</testsuite>')
                self.assertFalse(xml_proof(["a.A#test"],Path(tmp))["complete_pass"])
            p.write_text('<testsuite')
            self.assertFalse(xml_proof(["a.A#test"],Path(tmp))["complete_pass"])

    def test_nonzero_or_missing_video_never_pass(self):
        proof = {"complete_pass": True, "video_ok": True, "nonpass": []}
        self.assertEqual(status_for(0,True,proof),"PASS")
        self.assertEqual(status_for(15,True,proof),"NOT_PROVEN")
        self.assertEqual(status_for(0,False,proof),"NOT_PROVEN")
        proof["video_ok"] = False
        self.assertEqual(status_for(0,True,proof),"VIDEO_NOT_PROVEN")
        proof["nonpass"] = ["a.A#test"]
        self.assertEqual(status_for(10,True,proof),"FAIL_REVIEW")

    def test_aggregate_success(self):
        r = self.aggregate(self.good_proofs())
        self.assertEqual(r["status"],"SCOPED_DEVICE_PASS")
        self.assertEqual(r["passed"],30)
        self.assertEqual(len(r["duration_seconds"]),30)

    def test_aggregate_missing_and_duplicate_lane(self):
        p = self.good_proofs()
        self.assertEqual(self.aggregate(p[:2])["passed"],20)
        self.assertEqual(self.aggregate(p+[p[0]])["passed"],20)

    def test_no_stale_artifact_model_or_video(self):
        for key,value in (("commit","bad"),("apk_sha256",{}),("plan_sha256","bad"),
                          ("model","other"),("api","35"),("run_id","different"),
                          ("gcloud_exit",10),("video_ok",False),("videos",[])):
            with self.subTest(key=key):
                p = self.good_proofs()
                p[0][key] = value
                self.assertEqual(self.aggregate(p)["passed"],20)

    def test_apk_seal_and_tamper(self):
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp)
            (p/"commit.txt").write_text("a"*40)
            for name in ("app.apk","test.apk"):
                (p/name).write_text(name)
            identity = {n:digest(p/n) for n in ("app.apk","test.apk")}
            write(p/"identity.json",{"commit":"a"*40,"apk_sha256":identity})
            self.assertEqual(apk_identity(p,"a"*40),identity)
            (p/"test.apk").write_text("different")
            with self.assertRaises(ValueError):
                apk_identity(p,"a"*40)

    def test_catalog_physical_and_capacity(self):
        model = dict(form="PHYSICAL", formFactor="PHONE", supportedVersionIds=[API],
                     supportedAbis=["arm64-v8a"], perVersionInfo=[{"versionId":API,"deviceCapacity":"DEVICE_CAPACITY_HIGH"}])
        models = [dict(model,id="a-virtual",form="VIRTUAL"),
                  dict(model,id="b-deprecated",tags=["deprecated"]),
                  dict(model,id="c-no-real-video",lowFpsVideoRecording=True),
                  dict(model,id="d-tablet",formFactor="TABLET"),
                  dict(model,id="z-good"),
                  dict(model,id="a-low",perVersionInfo=[{"versionId":API,"deviceCapacity":"DEVICE_CAPACITY_LOW"}])]
        catalog = {"androidDeviceCatalog":{"models":models}}
        self.assertEqual(choose_model(catalog)["id"],"z-good")
        self.assertEqual(choose_model(catalog,"a-low")["id"],"a-low")
        with self.assertRaises(ValueError):
            choose_model(catalog,"a-virtual")

    def test_no_video(self):
        with tempfile.TemporaryDirectory() as tmp:
            self.assertFalse(video_proof(Path(tmp))["video_ok"])

    @unittest.skipUnless(shutil.which("ffmpeg") and shutil.which("ffprobe"), "ffmpeg unavailable in unit environment")
    def test_video_real_decode_and_corruption(self):
        # Synthetic video solely to test the verifier, not device run evidence.
        with tempfile.TemporaryDirectory() as tmp:
            p = Path(tmp)
            subprocess.run(["ffmpeg","-v","error","-f","lavfi","-i","color=c=blue:s=64x64:d=1",
                            "-c:v","mpeg4",str(p/"video.mp4")],check=True)
            self.assertTrue(video_proof(p)["video_ok"])
            (p/"broken.mp4").write_bytes(b"not a video")
            self.assertFalse(video_proof(p)["video_ok"])


if __name__ == "__main__":
    unittest.main()
