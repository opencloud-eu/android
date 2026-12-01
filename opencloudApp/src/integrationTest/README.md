### Integration tests

UI tests that run the app on an emulator and use it like a user would: enter the server URL, log in, open the account menu, remove the account. They run against `https://cloud.rc.opencloud.rocks` with the user `alan` / `demo`, so the emulator needs Internet access.

The tests use [Kaspresso][1]: Espresso for the screens of the app, UI Automator for everything outside of it (the Keycloak login page in Browser).


### 1. Run the tests

* Start an emulator and check that `adb devices` lists it.
* In a separate terminal, start the Kaspresso AdbServer and keep it running:
    - ```curl -fL -o adbserver-desktop.jar https://raw.githubusercontent.com/KasperskyLab/Kaspresso/v.1.6.0/artifacts/adbserver-desktop.jar```
    - ```java -jar adbserver-desktop.jar```
* Run all integration tests:
    - ```./gradlew :opencloudApp:connectedOriginalDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.annotation=eu.opencloud.android.IntegrationTest```
* Or a single test class:
    - ```./gradlew :opencloudApp:connectedOriginalDebugAndroidTest -Pandroid.testInstrumentationRunnerArguments.class=eu.opencloud.android.LoginTest```

Add `-Pandroid.testInstrumentationRunnerArguments.retries=1` to run a failed test once more, as CI does.

You can also run a test from Android Studio with the 'Play' button next to it. The AdbServer has to run in that case too.


### 2. How it works

* `screens/` describes each screen once (`StartScreen`, `LoginScreen`, `MainScreen`, ...). The tests use these objects and are written as steps: `step("login") { ... }`.
* Kaspresso retries a check until it passes or a timeout is reached, so the tests do not fail just because a view appears late.
* `@IntegrationTest` marks the tests that CI runs.
* `RetryRule` runs a failed test again if `retries` is set.
* `RemoveAccountsRule` removes all accounts before each attempt, so every test starts from the start screen.
* The AdbServer runs adb commands on the computer for the test on the device, e.g. to close a system dialog that covers the app. The current tests do not call it directly, but CI starts it as well.

The CI setup is in `.woodpecker/integration-test.yml`.


[1]: https://github.com/KasperskyLab/Kaspresso
