# Publishing to Maven Central

Publishing a stable GitHub Release **automatically publishes the signed artifacts to Maven Central**. There is no second approval in the Central Portal. Published versions are immutable.

## One-time setup

1. Check that the [Central Portal](https://central.sonatype.com/publishing/namespaces) account can publish under `io.github.yang-central.yangkit`. Generate a [Portal user token](https://central.sonatype.org/publish/generate-portal-token/) and [publish the signing public key](https://central.sonatype.org/publish/requirements/gpg/) to a supported keyserver.
2. Set four GitHub Actions secrets for the repository. Use `CENTRAL_USERNAME` and `CENTRAL_PASSWORD` for the two token fields, `MAVEN_GPG_KEY` for the ASCII-armored, passphrase-protected signing subkey and `MAVEN_GPG_PASSPHRASE` for its passphrase. Keep these values out of the repository and logs.

## Release a version

Use a released version of [yangkit-common](https://github.com/yang-central/yangkit-common/blob/main/RELEASING.md). Confirm it resolves from Maven Central before preparing YangKit.

1. Choose a new, unused numeric version in the form `X.Y.Z`. Update the parent version and all module parent references together.
2. Push a `release/**` branch to rehearse the build, tests, signing and bundle verification with a disposable key and uploads disabled. Merge the reviewed changes into `main` after CI passes.
3. Create a GitHub Release from the reviewed commit with the tag `vX.Y.Z` matching the POM. Check the tag and commit before clicking **Publish release**. A tag push, draft or prerelease does not publish to Central.
4. Follow the **Maven Central** workflow in GitHub Actions. It submits the signed bundle for automatic publication and waits up to 60 minutes for Central to report `PUBLISHED`. Public mirrors and search results may update later.

If the job times out or fails after upload, check the deployment ID from the log in [Central Portal](https://central.sonatype.com/publishing/deployments) before retrying. A timeout does not cancel an accepted deployment. Do not resubmit a version that is publishing or already published.
