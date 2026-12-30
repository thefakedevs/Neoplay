# Build and release

## Build locally

On Windows

```powershell
.\gradlew.bat build
```

On Linux or macOS

```bash
./gradlew build
```

Artifacts are written to `build/libs`. Install `neoplay-<version>-1.21.1-neoforge-all.jar` on the server.

## GitHub Actions

Pushes and pull requests run the Gradle build and release workflow, which invokes

```bash
./gradlew build -Pmod_version=<version>-1.21.1-neoforge
```

A release is published only when the first word of the commit subject is a version starting with `v`, following the convention from the Phone repository. A subject of `v0.0.7` builds version `0.0.7-1.21.1-neoforge`, creates the `v0.0.7` release, and uploads `build/libs/*-all.jar`. If `.github/release-notes/v0.0.7.md` exists, it is used as the release description. Regular commits only run the build.

## GitHub Pages

To enable the MkDocs site

1. Open the GitHub repository's Settings.
2. Open Pages.
3. Select GitHub Actions as the source.
4. Push to `main` or `master`.

The workflow runs

```bash
mkdocs build --strict
```

It publishes `site/` to GitHub Pages when Pages is enabled with GitHub Actions as the source. When Pages is disabled, the workflow builds the documentation and skips deployment.
