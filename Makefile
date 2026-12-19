# ==============================================================================
# Lix - Development & Verification Targets
# ==============================================================================

.PHONY: help dev dev-install dev-run test lint check compose-metrics backup-db android-test audit-call audit-list logcat logcat-clear clean

help:
	@echo "Lix targets:"
	@echo "  make dev             - Build debug APK (com.lix.app)"
	@echo "  make dev-install     - Build and install debug APK on connected device"
	@echo "  make dev-run         - Build, install, and launch Lix on connected device"
	@echo "  make test            - Run JVM unit tests"
	@echo "  make lint            - Run Android Lint on debug variant"
	@echo "  make check           - Build debug APK, run JVM and Python tests, and run lint"
	@echo "  make compose-metrics - Generate Compose compiler stability reports under app/build/compose_compiler/"
	@echo "  make backup-db       - Back up lix_sessions.db (+WAL/SHM) from device to .backups/"
	@echo "  make android-test    - Back up device DB and run instrumentation tests safely"
	@echo "  make audit-call      - Pull last call scorecard and logcat telemetry via adb"
	@echo "  make audit-list      - List the 10 most recent saved calls via adb"
	@echo "  make logcat          - Stream live Lix call and director telemetry"
	@echo "  make logcat-clear    - Clear device logcat buffer before a test call"
	@echo "  make clean           - Clean Gradle build outputs"

dev:
	./gradlew assembleDebug

dev-install:
	./gradlew installDebug

dev-run: dev-install
	adb shell am start -n com.lix.app/.MainActivity

test:
	./gradlew testDebugUnitTest

lint:
	./gradlew lintDebug

check:
	./gradlew assembleDebug testDebugUnitTest lintDebug
	python3 -B -m unittest discover -s scripts -p 'test_*.py'

compose-metrics:
	./gradlew compileDebugKotlin -PcomposeCompilerReports=true

backup-db:
	python3 ./scripts/backup_device_db.py

android-test: backup-db
	./gradlew assembleDebug assembleDebugAndroidTest
	adb install -r app/build/outputs/apk/debug/app-debug.apk
	adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
	python3 -B scripts/instrument.py

audit-call:
	python3 ./scripts/audit_last_call.py

audit-list:
	python3 ./scripts/audit_last_call.py --list

logcat:
	adb logcat -v threadtime -s LixCall LixDirector ReplayFix GeminiLiveTransport GeminiTurnAuditor

logcat-clear:
	adb logcat -c

clean:
	./gradlew clean
