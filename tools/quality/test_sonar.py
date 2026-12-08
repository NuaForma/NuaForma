import tempfile
from pathlib import Path
import unittest
from unittest.mock import patch

import check_coverage
from sonar_event import eligible


class SonarEventTest(unittest.TestCase):
    def check_event(self, name="pull_request", ref="refs/pull/1/merge", repo="NuaForma/NuaForma",
                    actor="maintainer", head="NuaForma/NuaForma", base="develop", author="maintainer",
                    action="opened"):
        event = {"action": action, "pull_request": {
            "head": {"repo": {"full_name": head}},
            "base": {"repo": {"full_name": "NuaForma/NuaForma"}, "ref": base},
            "user": {"login": author},
        }}
        return eligible(name, ref, repo, actor, event)

    def test_trusted_prs(self):
        for base in ("main", "develop"):
            for action in ("opened", "synchronize", "reopened"):
                self.assertTrue(self.check_event(base=base, action=action))

    def test_branches_and_dispatch(self):
        for name in ("push", "workflow_dispatch"):
            for branch in ("main", "develop"):
                self.assertTrue(self.check_event(name=name, ref=f"refs/heads/{branch}"))
            self.assertFalse(self.check_event(name=name, ref="refs/heads/codex/test"))
            self.assertFalse(self.check_event(name=name, ref="refs/tags/v1"))

    def test_untrusted_events(self):
        for values in ({"head": "attacker/fork"}, {"head": None}, {"base": "other"},
                       {"actor": "dependabot[bot]"}, {"author": "dependabot[bot]"},
                       {"repo": "other/fork"}, {"name": "pull_request_target"},
                       {"name": "workflow_run"}, {"action": "closed"}):
            with self.subTest(values=values):
                self.assertFalse(self.check_event(**values))
        self.assertFalse(eligible("pull_request", "", "NuaForma/NuaForma", "maintainer", {}))

    def test_workflow_secret_boundary(self):
        workflow = (check_coverage.ROOT / ".github/workflows/build.yml").read_text()
        self.assertIn("  push:\n    branches: [main, develop]\n", workflow)
        self.assertIn("  pull_request:\n    branches: [main, develop]\n", workflow)
        self.assertEqual(workflow.count("secrets.SONAR_TOKEN"), 1)
        scan = workflow.split("- name: Analyze with SonarQube Cloud\n", 1)[1]
        self.assertIn("if: steps.sonar.outputs.analyze == 'true' && steps.coverage.outputs.submit == 'true'", scan)
        self.assertIn('if [ -z "$SONAR_TOKEN" ]; then', scan)
        self.assertIn("exit 1", scan)
        self.assertIn("-x test -x coverageReport", scan)
        self.assertNotIn("pull_request_target", workflow)
        self.assertNotIn("continue-on-error", workflow)
        self.assertIn("persist-credentials: false", workflow)
        self.assertIn("fetch-depth: 0", workflow)
        self.assertIn("python3 tools/quality/probe_dependency_verification.py", workflow)

    def test_analysis_consumes_only_this_workflows_verified_report(self):
        workflow = (check_coverage.ROOT / ".github/workflows/build.yml").read_text()
        build, tail = workflow.split("\n  sonar:\n", 1)
        sonar, snapshot = tail.split("\n  snapshot:\n", 1)
        self.assertIn("timeout-minutes: 45", build)
        self.assertIn("python3 tools/quality/check_coverage.py", build)
        self.assertIn("name: sonar-input-${{ github.sha }}", build)
        self.assertIn("needs: build", sonar)
        self.assertIn("uses: actions/download-artifact@", sonar)
        self.assertIn("name: sonar-input-${{ github.sha }}", sonar)
        self.assertNotIn("github-token:", sonar)
        self.assertNotIn("run-id:", sonar)
        self.assertIn('test "$(cat build/sonar-input/revision.txt)" = "$GITHUB_SHA"', sonar)
        self.assertIn("test -s build/sonar-input/coverageReport.xml", sonar)
        self.assertIn("needs: [build, sonar]", snapshot)
        self.assertNotIn("secrets.SONAR_TOKEN", build)

    def test_only_coverage_job_runs_the_full_product_suite(self):
        workflow = (check_coverage.ROOT / ".github/workflows/build.yml").read_text()
        build = workflow.split("- name: Build and test all modules\n", 1)[1].split("      - name:", 1)[0]
        self.assertIn("if: steps.reuse.outputs.reuse != 'true' && matrix.java == '25'", build)
        self.assertIn("build coverageReport -Pcoverage=true", build)
        self.assertEqual(workflow.count("./gradlew --no-daemon build "), 1)
        native = (check_coverage.ROOT / ".github/workflows/native-container.yml").read_text()
        self.assertNotIn("./gradlew --no-daemon build ", native)
        self.assertIn("tools/container/qualify_endpoints.py", native)
        self.assertIn("tools/container/qualify_java_runtime.py", native)

    def test_pr_jobs_replace_stale_runs_while_branch_workflows_keep_their_queue(self):
        workflow = (check_coverage.ROOT / ".github/workflows/build.yml").read_text()
        workflow_concurrency, jobs = workflow.split("\njobs:\n", 1)
        self.assertIn("format('pr-run-{0}', github.run_id) || github.ref", workflow_concurrency)
        self.assertIn("  queue: max\n  cancel-in-progress: false", workflow_concurrency)
        self.assertIn("format('pr-{0}', github.event.pull_request.number)", jobs)
        self.assertIn("-java-${{ matrix.java }}", jobs)
        self.assertIn("cancel-in-progress: ${{ github.event_name == 'pull_request' }}", jobs)


class CoverageInventoryTest(unittest.TestCase):
    def test_inventory_requires_covered_reader_and_layout_entry_points(self):
        for class_name, method in (
            ("dev/nuaforma/docx/pdf/adapters/nativeengine/NativeDocxReader", "readDocument"),
            ("dev/nuaforma/pdf/internal/PageLayouter", "layout"),
        ):
            with self.subTest(method=method), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                main = root / "module/build/classes/kotlin/main"
                production_class = main / (class_name + ".class")
                production_class.parent.mkdir(parents=True)
                production_class.touch()
                report = root / check_coverage.REPORT
                report.parent.mkdir(parents=True)
                template = (f'<report><package><class name="{class_name}"><method name="{method}">'
                            '<counter type="LINE" covered="{covered}" missed="2"/></method>'
                            '<counter type="LINE" covered="1" missed="2"/></class></package>'
                            '<counter type="LINE" covered="1" missed="2"/></report>')
                with patch.object(check_coverage, "MODULES", ("module",)):
                    report.write_text(template.format(covered=0))
                    with self.assertRaisesRegex(ValueError, f"{method}.*instrumentation"):
                        check_coverage.validate(root)
                    report.write_text(template.format(covered=1))
                    self.assertEqual(check_coverage.validate(root)["LINE"]["covered"], "1")

    def test_inventory_rejects_missing_data_and_test_classes(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            main = root / "module/build/classes/kotlin/main/example"
            main.mkdir(parents=True)
            (main / "Production.class").touch()
            test = root / "module/build/classes/kotlin/test/example"
            test.mkdir(parents=True)
            (test / "Test.class").touch()
            report = root / check_coverage.REPORT
            report.parent.mkdir(parents=True)
            report.write_text('<report><package><class name="example/Production"/></package>'
                              '<counter type="LINE" covered="1" missed="2"/></report>')
            with patch.object(check_coverage, "MODULES", ("module",)):
                with self.assertRaisesRegex(ValueError, "execution data"):
                    check_coverage.validate(root)
                execution = root / "module/build/jacoco/test.exec"
                execution.parent.mkdir(parents=True)
                execution.touch()
                self.assertEqual(check_coverage.validate(root)["LINE"]["missed"], "2")
                report.write_text(report.read_text().replace('</package>', '<class name="example/Test"/></package>'))
                with self.assertRaisesRegex(ValueError, "non-production"):
                    check_coverage.validate(root)

    def test_module_without_jvm_tests_remains_measured(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            main = root / "module/build/classes/kotlin/main/example"
            main.mkdir(parents=True)
            (main / "Production.class").touch()
            report = root / check_coverage.REPORT
            report.parent.mkdir(parents=True)
            report.write_text('<report><package><class name="example/Production"/></package>'
                              '<counter type="LINE" covered="1" missed="2"/></report>')
            with patch.object(check_coverage, "MODULES", ("module",)):
                self.assertEqual(check_coverage.validate(root)["LINE"]["missed"], "2")

    def test_empty_and_missing_module_inventory(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            report = root / check_coverage.REPORT
            report.parent.mkdir(parents=True)
            report.write_text('<report><counter type="LINE" covered="0" missed="10"/></report>')
            with patch.object(check_coverage, "MODULES", ("missing",)):
                with self.assertRaisesRegex(ValueError, "production coverage inventory"):
                    check_coverage.validate(root)
            with patch.object(check_coverage, "MODULES", ()):
                with self.assertRaisesRegex(ValueError, "No covered production lines"):
                    check_coverage.validate(root)


if __name__ == "__main__":
    unittest.main()
