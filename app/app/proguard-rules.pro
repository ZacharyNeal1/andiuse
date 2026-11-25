# R8 keep rules for the release build.
#
# Nothing is added here yet: AGP generates keep rules for every class referenced
# from AndroidManifest.xml (activities, services, receivers) automatically, and
# the agent runtime uses no reflection.
#
# If R8 starts stripping something in release-only, reproduce it with:
#   ./gradlew.bat :app:assembleRelease
# and add the narrowest rule that fixes it.
