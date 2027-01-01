import importlib.util
from pathlib import Path
from subprocess import CompletedProcess
import unittest
from unittest.mock import patch


ROOT = Path(__file__).resolve().parents[1]
SPEC = importlib.util.spec_from_file_location("mac_review", ROOT / "macOS/review.py")
review = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(review)


class ReviewCleanupTests(unittest.TestCase):
    def test_only_current_private_report_and_executable_are_eligible(self):
        path = str(review.APP)
        report = b"REVIEW_PID 12345\nSTEP opened\n"
        with patch.object(review.subprocess, "run") as query, patch.object(review.os, "kill") as send:
            for wrong in (b"", b"REVIEW_PID 1\n", b"STEP REVIEW_PID 12345\n"):
                review.stop_review(wrong, "here")
            query.assert_not_called()
            for line in (f"{path} -reviewRun another -reviewReader", f"{path}2 -reviewRun here -reviewReader",
                         "/Applications/ReVenera -reviewRun here -reviewReader"):
                query.return_value = CompletedProcess([], 0, line)
                review.stop_review(report, "here")
            send.assert_not_called()

        with patch.object(review.subprocess, "run") as query, patch.object(review.os, "kill") as send, \
                patch.object(review.time, "sleep"):
            query.side_effect = [CompletedProcess([], 0, f"{path} -reviewRun here -reviewReader"),
                                 CompletedProcess([], 0, f"{path} -reviewRun different -reviewReader")]
            review.stop_review(report, "here")
            send.assert_called_once_with(12345, review.signal.SIGTERM)
            self.assertEqual(query.call_count, 2)
