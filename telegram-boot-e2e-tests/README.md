# End-to-end tests

With JDK 21 and Gradle 8.14.3, run from the checkout root:

```sh
gradle :telegram-boot-e2e-tests:test
gradle clean test
```

The E2E suite starts the sample app with the embedded emulator and temporary data directories. It drives Telegram updates and callbacks through the emulator and submits the web UI's actual HTTP forms. Open [the E2E test report](build/reports/tests/test/index.html) after the run. The full suite generates a test report at `build/reports/tests/test/index.html` in each tested module.

For the manual restart and sign-in checks, follow the [sample walkthrough](../examples/telegram-boot-sample-app/README.md).
