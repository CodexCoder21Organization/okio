#!/usr/bin/env python3
"""Guard workflow action references against the selected publisher policy."""
import pathlib
import re
import unittest


class WorkflowActionPolicyTest(unittest.TestCase):
    def test_workflows_use_allowed_publishers(self):
        # Mirrors the organization's GitHub-owned/verified-only action policy.
        # Gradle is the only verified third-party publisher these workflows use.
        rejected = []
        for workflow in sorted((pathlib.Path(__file__).resolve().parents[1] / '.github/workflows').glob('*')):
            if workflow.suffix not in ('.yml', '.yaml'):
                continue
            for action in re.findall(r'^\s*-?\s*uses:\s*([^\s#]+)', workflow.read_text(), re.MULTILINE):
                if not action.startswith(('actions/', 'gradle/actions/')):
                    rejected.append(f'{workflow.name}: {action}')
        self.assertEqual([], rejected, 'Workflow actions must be GitHub-owned or from the existing verified Gradle publisher')

    def test_existing_workloads_remain(self):
        workflow = (pathlib.Path(__file__).resolve().parents[1] / '.github/workflows/build.yml').read_text()
        self.assertEqual(['jvm', 'emulator', 'loom', 'all-platforms', 'publish', 'publish-website', 'workflow-scripts'],
                         re.findall(r'^  ([a-z-]+):$', workflow.split('jobs:', 1)[1], re.MULTILINE))
        for command in ('-Dtest.java.version=${{ matrix.java-version }} build --stacktrace',
                        ':okio-assetfilesystem:connectedCheck', '-DloomEnabled=true build',
                        './gradlew build', './gradlew build -Dkwasm=false',
                        './gradlew publish --stacktrace', '.buildscript/prepare_mkdocs.sh',
                        'mkdocs build', '.buildscript/restore_v1_docs.sh'):
            self.assertIn(command, workflow)
        self.assertEqual(2, workflow.count("if: github.repository == 'lysine-dev/okio' && github.ref == 'refs/heads/main'"))
        self.assertIn('os: [ macos-26, ubuntu-latest, windows-latest ]', workflow)
        self.assertIn('needs: [jvm, all-platforms, emulator]', workflow)

    def test_jvm_job_installs_the_requested_test_jdk_before_the_build_jdk(self):
        workflow = (pathlib.Path(__file__).resolve().parents[1] / '.github/workflows/build.yml').read_text()
        job = workflow.split('  jvm:\n', 1)[1].split('  emulator:\n', 1)[0]
        self.assertIn('java-version:\n          - 8\n          - 11\n          - 17\n          - latest', job)
        steps = job.split('\n      - ')[1:]
        setup = [step for step in steps if step.startswith('uses: actions/setup-java@')]
        self.assertEqual(2, len(setup))
        test_jdk, build_jdk = setup
        self.assertIn('id: test-jdk', test_jdk)
        self.assertIn("if: matrix.java-version != 'latest'", test_jdk)
        self.assertIn('java-version: ${{ matrix.java-version }}', test_jdk)
        self.assertIn('id: build-jdk', build_jdk)
        self.assertNotIn('if:', build_jdk)
        self.assertIn('java-version-file: .github/workflows/.java-version', build_jdk)
        test = next(step for step in steps if step.startswith('name: Test\n'))
        self.assertLess(steps.index(build_jdk), steps.index(test))
        self.assertIn('TEST_JAVA_HOME: ${{ steps.test-jdk.outputs.path || steps.build-jdk.outputs.path }}', test)
        self.assertIn('-Porg.gradle.java.installations.fromEnv=TEST_JAVA_HOME', test)


if __name__ == '__main__':
    unittest.main()
