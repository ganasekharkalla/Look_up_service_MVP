# Rolling back the scaffold merge

The merge of `scaffold` into `main` is one merge commit, titled `Merge scaffold into main`. The state of `main` before it is kept on GitHub as the annotated tag `main-before-scaffold`, which points at `996b176` (PR #3, the last commit of `main` before the merge). The `scaffold` branch still holds every source commit, so no work is lost by rolling back.

Find the merge commit:

```bash
git fetch origin --tags
git log --merges --format='%H %s' --grep='Merge scaffold into main' -1
```

Confirm what the merge changed, relative to the tag:

```bash
git diff --stat main-before-scaffold origin/main
```

## Option 1: revert the merge (recommended)

This adds a new commit that undoes the merge. History is kept, and anyone who has pulled stays in sync.

```bash
git checkout main
git pull --ff-only origin main
MERGE=$(git log --merges --format=%H --grep='Merge scaffold into main' -1)
git revert -m 1 --no-edit "$MERGE"
git push origin main
```

`-m 1` keeps the first parent, which is the pre-merge `main`. After the push, this command should print nothing, which shows `main` matches the pre-merge tree:

```bash
git diff --stat main-before-scaffold origin/main
```

To merge `scaffold` again later, first revert the revert. Git still records `scaffold` as merged, so a plain `git merge scaffold` would do nothing until the revert of the revert is in place:

```bash
REVERT=$(git log --format=%H --grep='Revert "Merge scaffold into main"' -1)
git revert --no-edit "$REVERT"
```

## Option 2: reset `main` to the tag (rewrites history)

Use this only with the group's agreement. It removes the merge from `main`, so everyone who pulled it has to reset too.

```bash
git checkout main
git reset --hard main-before-scaffold
git push --force-with-lease origin main
```

Everyone else then runs:

```bash
git fetch origin
git checkout main
git reset --hard origin/main
```

## Option 3: local only, before pushing

If the merge has not been pushed, reset the local branch and nothing on GitHub changes:

```bash
git checkout main
git reset --hard main-before-scaffold
```

## Keeping the tag

The tag is the anchor for every option above. Do not delete `main-before-scaffold` from the remote.
