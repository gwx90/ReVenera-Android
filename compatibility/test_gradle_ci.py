from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import TestCase

from gradle_ci import download_error


class GradleDownloads(TestCase):
    def test_only_transient_maven_status(self):
        failure = "Could not GET 'https://repo.maven.apache.org/maven2/a.jar'. Received status code "
        self.assertTrue(download_error(failure + "429", []))
        self.assertTrue(download_error(failure + "503", []))
        self.assertFalse(download_error(failure + "404", []))
        self.assertFalse(download_error("BUILD FAILED", []))

    def test_never_retry_an_assertion_alongside_a_runtime_fetch_error(self):
        with TemporaryDirectory() as tmp:
            report = Path(tmp) / "TEST-Android.xml"
            trace = "at MavenArtifactFetcher.java:133. Caused by: java.io.IOException"
            failed = f"<testcase><failure>{trace}</failure></testcase>"
            report.write_text(f"<testsuite>{failed}</testsuite>")
            self.assertTrue(download_error(trace, [report]))
            assertion = "<testcase><failure>Expected 2 but was 1</failure></testcase>"
            report.write_text(f"<testsuite>{failed}{assertion}</testsuite>")
            self.assertFalse(download_error(trace, [report]))
            self.assertFalse(download_error(trace, []))
