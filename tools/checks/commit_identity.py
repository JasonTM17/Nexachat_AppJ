"""Commit credit for the owner and approved NexaChat collaborators."""

from __future__ import annotations

import argparse
import hashlib
import re
import subprocess
from pathlib import Path


OWNER = "JasonTM17"
COLLABORATOR = "reality8080"
OWNER_NAME = "Nguyen Tien Son"
OWNER_EMAIL = "jasonbmt06@gmail.com"
# Both of the collaborator's existing Git email aliases resolve to this account.
COLLABORATOR_EMAIL_HASHES = {
    "066fa5b7f1c31af7300405c77d2d12d90c1989846eb4adab59150bc0dfb3a492",
    "ae162ae7a776d9873d1f48c2746996bd6be5d62785019a3c20a010c018397e1b",
}
# Additional approved contributor accounts keyed by lowercase Git email hash.
APPROVED_COLLABORATOR_LOGINS = {
    "dd217dcb1599b10d35799b2040270535cf3fb83988533748ce9f29b5e115520c": "hcinnamon",
}
FORBIDDEN_ATTRIBUTION = re.compile(
    r"co-authored-by|generated[ -]with|generated[ -]by|made[ -]with"
    r"|devin-ai-integration|vibe@mistral\.ai|noreply.*\[bot\]",
    re.IGNORECASE,
)


def author_login(name: str, email: str) -> str | None:
    normalized = email.lower()
    if normalized == OWNER_EMAIL:
        return OWNER if name == OWNER_NAME else None
    digest = hashlib.sha256(normalized.encode("utf-8")).hexdigest()
    if digest in COLLABORATOR_EMAIL_HASHES:
        return COLLABORATOR
    return APPROVED_COLLABORATOR_LOGINS.get(digest)


def check_pr_author(pr_author: str, association: str, commit_author: str, github_author: str) -> None:
    if association not in {"OWNER", "MEMBER", "COLLABORATOR"}:
        raise ValueError("PR author must be an owner, member or collaborator")
    if commit_author.lower() != github_author.lower():
        raise ValueError("GitHub did not associate the commit with its approved author")
    if pr_author.lower() != commit_author.lower() and not (
        pr_author.lower() == OWNER.lower() and association == "OWNER"
    ):
        raise ValueError("Only the author or repository owner can submit a commit")


def check_history(root: Path, revs: list[str], *, repo: str = "", pr_author: str = "", association: str = "") -> None:
    output = subprocess.check_output(
        [
            "git", "-C", str(root), "log", "-z",
            "--format=%H%x00%ae%x00%ce%x00%an%x00%cn%x00%B", *revs, "--",
        ],
        encoding="utf-8",
        errors="replace",
        timeout=15,
    )
    if not output:
        if repo:
            raise ValueError("PR has no commits to verify")
        return
    fields = output.removesuffix("\x00").split("\x00")
    if len(fields) % 6:
        raise ValueError("malformed Git identity log")
    for sha, author, committer, author_name, committer_name, body in zip(
        *(iter(fields),) * 6, strict=True
    ):
        if any(FORBIDDEN_ATTRIBUTION.search(field) for field in (
            author, committer, author_name, committer_name, body,
        )):
            raise ValueError(f"{sha}: forbidden commit attribution or bot identity")
        login = author_login(author_name, author)
        if login is None:
            raise ValueError(f"{sha}: unapproved Git author")
        github_web_flow = committer_name == "GitHub" and committer.lower() == "noreply@github.com"
        if author_login(committer_name, committer) not in {login, OWNER} and not github_web_flow:
            raise ValueError(f"{sha}: unapproved Git committer")
        if repo:
            github_author = subprocess.check_output(
                ["gh", "api", f"repos/{repo}/commits/{sha}", "--jq", ".author.login // empty"],
                encoding="utf-8",
                timeout=20,
            ).strip()
            try:
                check_pr_author(pr_author, association, login, github_author)
            except ValueError as exc:
                raise ValueError(f"{sha}: {exc}") from None


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("range")
    parser.add_argument("--repo", default="")
    parser.add_argument("--pr-author", default="")
    parser.add_argument("--association", default="")
    args = parser.parse_args()
    try:
        check_history(
            Path(__file__).resolve().parents[2], [args.range], repo=args.repo,
            pr_author=args.pr_author, association=args.association,
        )
    except (subprocess.SubprocessError, ValueError) as exc:
        parser.exit(1, f"Commit identity check failed: {exc}\n")


if __name__ == "__main__":
    main()
