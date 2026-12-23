# PrintJet: build mirror

Public copy of PrintJet for iPhone (`printjet/ios`) and Android (`printjet/app`), so that GitHub's machines can
build and test them.

- **iOS build:** every push that changes the iPhone app. The unsigned `.ipa` is an artifact of the run.
- **iOS screenshots:** when the commit message contains `[screens]`.
- **Android:** every push that changes the Android app: a build and the whole test suite.
