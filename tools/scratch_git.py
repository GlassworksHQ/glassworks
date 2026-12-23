"""Keeps a test's own git repositories apart from the repository the tests run from.

`git -C <folder>` and `cwd` don't choose the repository when GIT_DIR is set: git then reads and writes the one GIT_DIR
names. A test's `git init` and `git config user.name Test` once went into the real repository's config that way, and
git failed in every worktree (#3949). A test that makes a repository calls `leave_the_real_one()` when it's imported.
"""
import os


def leave_the_real_one():
    """Drops every GIT_* variable from this process, and so from every git it or the code it tests starts."""
    for name in [n for n in os.environ if n.startswith("GIT_")]:
        del os.environ[name]
