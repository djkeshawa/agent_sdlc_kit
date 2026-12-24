# Releasing

`main` is live: what reaches `main` on the server, or gets a tag there, goes to all users within minutes and cannot be called back.

1. Make the branch `release/<version>` from `main`.
2. Set the version in `package.json` and `src/version.js`.
3. Put a new section on top of `CHANGELOG.md`, below its title: `## <version> - <YYYY-MM-DD>`.
   - `### Added` lists the `feat:` commits since the last tag, `### Fixed` the `fix:` commits, oldest first.
   - One line each: `- ` and the subject without its prefix, with a capital first letter.
   - Other commits are not listed. A commit that was reverted did not happen: leave out both.
4. Push the branch. Mara reviews it, merges it and sets the tag. Nobody else pushes to `main` or pushes tags.
