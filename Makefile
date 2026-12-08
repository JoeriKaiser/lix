# ==============================================================================
# Lix - Development & Verification Targets
# ==============================================================================

.PHONY: help dev dev-install test lint check audit-call clean

help:
	@echo "Lix targets:"
	@echo "  make dev          - Build debug APK (com.lix.app)"
	@echo "  make dev-install  - Build and install debug APK on connected device"
	@echo "  make test         - Run JVM unit tests"
	@echo "  make lint         - Run Android Lint on debug variant"
	@echo "  make check        - Build debug APK, run unit tests, and run lint"
	@echo "  make audit-call   - Pull last call scorecard and logcat telemetry via adb"
	@echo "  make clean        - Clean Gradle build outputs"

dev:
	./gradlew assembleDebug

dev-install:
	./gradlew installDebug

test:
	./gradlew testDebugUnitTest

lint:
	./gradlew lintDebug

check:
	./gradlew assembleDebug testDebugUnitTest lintDebug

audit-call:
	python3 ./scripts/audit_last_call.py

clean:
	./gradlew clean
