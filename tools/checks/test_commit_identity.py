import hashlib
import unittest
from pathlib import Path
from unittest.mock import patch

from tools.checks import commit_identity as identity


class CommitIdentityTest(unittest.TestCase):
    colleague_email = "colleague@example.test"
    repo = "owner/example"

    def check_records(self, records, **pr):
        def git_record(author, committer, name, message):
            author_name = identity.OWNER_NAME if author == identity.OWNER_EMAIL else "Colleague"
            return "\x00".join(("sha", author, committer, author_name, name, message)) + "\x00"

        log = "".join(git_record(*record) for record in records)
        colleague_hash = hashlib.sha256(self.colleague_email.encode()).hexdigest()
        with (
            patch.object(identity, "COLLABORATOR_EMAIL_HASHES", {colleague_hash}),
            patch.object(identity.subprocess, "check_output", side_effect=[
                log, *(f"{login}\n" for login in pr.pop("github_authors", [])),
            ]),
        ):
            identity.check_history(Path("."), ["base..head"], **pr)

    def test_owner_submission_preserves_collaborator_author(self):
        self.check_records(
            [
                (self.colleague_email, self.colleague_email, "Colleague", "test: improve QA"),
                (identity.OWNER_EMAIL, identity.OWNER_EMAIL, identity.OWNER_NAME, "test: add fixture"),
            ],
            repo=self.repo, pr_author=identity.OWNER, association="OWNER",
            github_authors=[identity.COLLABORATOR, identity.OWNER],
        )

    def test_web_rebase_keeps_collaborator_in_history(self):
        self.check_records([
            (self.colleague_email, "noreply@github.com", "GitHub", "test: keep original credit"),
        ])

    def test_unknown_author_and_committer_are_rejected(self):
        for author, committer in (
            ("unknown@example.test", identity.OWNER_EMAIL),
            (self.colleague_email, "unknown@example.test"),
        ):
            with self.subTest(author=author, committer=committer), self.assertRaisesRegex(
                ValueError, "unapproved Git"
            ):
                self.check_records([(author, committer, "Unknown", "")])

    def test_additional_approved_collaborator_hash_returns_its_login(self):
        digest = hashlib.sha256(self.colleague_email.encode()).hexdigest()
        with patch.dict(identity.APPROVED_COLLABORATOR_LOGINS, {digest: "hcinnamon"}, clear=True):
            self.assertEqual(
                identity.author_login("hcinnamon", self.colleague_email), "hcinnamon"
            )
        self.assertIsNone(identity.author_login("hcinnamon", "unknown@example.test"))

    def test_owner_email_also_requires_owner_name(self):
        self.assertIsNone(identity.author_login("Other Name", identity.OWNER_EMAIL))
        with self.assertRaisesRegex(ValueError, "unapproved Git committer"):
            self.check_records([(identity.OWNER_EMAIL, identity.OWNER_EMAIL, "Other Name", "")])

    def test_trailers_and_bot_identity_are_rejected(self):
        for name, message in (
            (identity.OWNER_NAME, "test: title\n\nCo-Authored-By: Someone"),
            (identity.OWNER_NAME, "test: title\n\nGenerated-by: Tool"),
            ("devin-ai-integration[bot]", "test: title"),
        ):
            with self.subTest(name=name, message=message), self.assertRaisesRegex(
                ValueError, "forbidden commit attribution"
            ):
                self.check_records([(self.colleague_email, identity.OWNER_EMAIL, name, message)])

    def test_github_must_resolve_the_approved_account(self):
        for github_author in ("", "different-user"):
            with self.subTest(github_author=github_author), self.assertRaisesRegex(
                ValueError, "did not associate"
            ):
                self.check_records(
                    [(self.colleague_email, self.colleague_email, "Colleague", "")],
                    repo=self.repo, pr_author=identity.OWNER, association="OWNER",
                    github_authors=[github_author],
                )

    def test_only_author_or_owner_can_submit_a_pr(self):
        records = [(self.colleague_email, self.colleague_email, "Colleague", "")]
        self.check_records(
            records, repo=self.repo, pr_author=identity.COLLABORATOR, association="COLLABORATOR",
            github_authors=[identity.COLLABORATOR],
        )
        for login, association in (("other-member", "MEMBER"), (identity.COLLABORATOR, "NONE")):
            with self.subTest(login=login, association=association), self.assertRaisesRegex(
                ValueError, "PR author must be|Only the author"
            ):
                self.check_records(
                    records, repo=self.repo, pr_author=login, association=association,
                    github_authors=[identity.COLLABORATOR],
                )


if __name__ == "__main__":
    unittest.main()
