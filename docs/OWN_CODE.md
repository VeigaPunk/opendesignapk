# How OPD Code changes itself

Ask for a change to OPD Code in any of its chats, for example "make the text in this app bigger". What happens then:

1. The app fetches its own source as a project called "OPD Code itself", once, and makes a branch `own-code/…` for it.
   The request goes on in a chat there. You can also write in that project directly.
2. The model edits the files and calls `update_app`. The app commits them to the branch and starts
   [`own-code.yml`](../.github/workflows/own-code.yml), which compiles, runs the unit tests and packages the app. That takes
   five to ten minutes. What fails goes back to the model, which fixes it and tries again.
3. The phone downloads the unsigned app, signs it with the key in its secure storage and checks that Android would accept it.
4. An **Install** button appears above the chat. Android asks once more, replaces the app and keeps its data.

## Set up once

Everything is in the app under **Settings, Change this app**.

- **GitHub**: connect an account that may push to `VeigaPunk/opendesignapk`. A fine-grained token needs write access to
  Contents and Actions.
- **Signing key**: pick the `.p12` file with the key that signed the installed copy, and type its password. Android only
  accepts an update with the same signature. The key goes into the Android Keystore, where it can sign but not be read.
  Delete the file from the phone afterwards.
- At the first install Android asks whether OPD Code may install apps.

`own-code.yml` has to be on the default branch, because GitHub starts a workflow by hand only from there.

## Versions

A version built this way is called like the source it came from plus the number of the build, such as `0.6.6+own.12`, and has the
same version code. So the official APK of that release, and every later one, installs over it.

**If a change breaks the app**, install the official APK from the
[downloads branch](https://github.com/VeigaPunk/opendesignapk/tree/downloads) over it. Data stays, unless the change itself damaged it.
Do not uninstall the app first, because that deletes its projects and keys.

To start again from the newest source, bring it in again in Settings. Earlier copies stay as projects. To make a change
part of the official app, open a pull request from its branch.

## What is left out

A project holds only what the app is built from (`OwnSource.keeps`): `coder`, the `core` modules it uses and the Gradle files.
The bundled Open Design content, the workflows, OPD Studio and the gateway stay as they are on the branch.
The iPhone app has no such feature: iOS does not let an app install apps.

## For a fork

Change `REPOSITORY` in `OwnSource.kt`, sign the app with your own key and enable Actions in the fork.
