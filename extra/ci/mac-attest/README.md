# macOS checks on Gilly's Mac, signed

The hosted `macos-latest` runner is scarce. Pull requests and pushes to `dev` are tested on Gilly's
Mac instead, and GitHub verifies the result.

1. A LaunchDaemon on the Mac runs `attest.py poll` every 5 minutes as a separate macOS user,
   `hfsci`, which cannot read Gilly's home, keychain, SSH keys or `~/HFStudio`.
2. `poll` lists the heads of `dev`, `master` and open pull requests from branches of this
   repository (fork pull requests never run here). For each head with no
   `macos-arm64/local-signed` status it runs `run.sh` (the same steps as the hosted
   `macos-arm64` job), signs `repo|sha|state|summary` with an Ed25519 key that exists only in
   `~hfsci/hfstudio-mac-ci/ed25519.pem`, and posts the signature in the status description.
3. `.github/workflows/mac-attest.yml` runs on that status, verifies the signature against
   `mac-ci.pub` in this folder, and posts `macos-arm64/local`. That is the context a branch rule
   requires, pinned to the GitHub Actions app so only the workflow can satisfy it.

The poller and `run.sh` come from a copy installed in `~hfsci/hfstudio-mac-ci/tools/`, not from
the commit under test, so a pushed branch cannot change how its own result is signed. The commit's
code (`build.xml`, the checks) still runs, as it would on any runner: that is what is being tested.

What it does not protect against: anyone who can push to `dev` can change `mac-ci.pub` or the
workflow. Today that is Gilly and his Claude sessions.

When the Mac is asleep or off, nothing is posted and a required check waits; a status appears
within 5 minutes of the Mac waking.

## Setup on the Mac (once, needs admin)

```sh
# first: System Settings > Users & Groups > Add User, a Standard user named hfsci
sudo -u hfsci -i bash -c '
  mkdir -p ~/hfstudio-mac-ci/tools && cd ~/hfstudio-mac-ci
  /usr/bin/python3 -m venv venv && venv/bin/pip install --quiet cryptography==50.0.1
  # copy attest.py and run.sh from a reviewed dev checkout into tools/
  venv/bin/python3 tools/attest.py keygen      # prints the public key for mac-ci.pub
'
# the token: fine-grained, this repository only, Commit statuses read and write, nothing else
sudo -u hfsci -i bash -c 'umask 077; cat > ~/hfstudio-mac-ci/github-token'   # paste, Ctrl-D
sudo cp space.gilly.hfstudio-mac-ci.plist /Library/LaunchDaemons/
sudo launchctl bootstrap system /Library/LaunchDaemons/space.gilly.hfstudio-mac-ci.plist
```

Java 25 and ant come from the shared Homebrew prefix (`/opt/homebrew`); `run.sh` finds Java with
`/usr/libexec/java_home -v 25`. Logs: `~hfsci/hfstudio-mac-ci/poll.log` and `logs/<sha>.log`.

To stop it: `sudo launchctl bootout system/space.gilly.hfstudio-mac-ci`.

## Test

`python3 -m unittest discover -s extra/ci/mac-attest -p 'test_*.py'`: a valid status verifies;
a flipped state, another commit, an edited summary, another key or no signature does not.
