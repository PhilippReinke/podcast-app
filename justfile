# Build the debug APK using the globally installed Gradle.
build:
    gradle :app:assembleDebug

# Build and install on the running emulator.
install: build
    adb -e install -r app/build/outputs/apk/debug/app-debug.apk

# Build, install, and launch.
run: install
    adb -e shell am start -W -n com.example.counter/.MainActivity

# Start the existing AVD. Keep this running in a separate terminal.
emu:
    emulator -avd dev_phone

clean:
    gradle clean
