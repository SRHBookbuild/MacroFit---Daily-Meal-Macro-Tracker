# MacroFit Android Health Sync

This companion reads the signed-in account’s MacroFit cloud journal and writes nutrition entries to Health Connect. Verify it with a synthetic journal before using it with personal data.

## Checks before Samsung testing

1. In PR #8, use the **Health Sync validation** push run for the current commit. The job must pass the synthetic browser account-isolation test, Android unit tests, Android lint, APK assembly, and APK signature verification. A compilation-only artifact is not a substitute.
2. Confirm the test APK is built for a test environment or use a dedicated test account containing only synthetic meals. Do not change the live Supabase email template. Check the deployed table and rules using `tests/supabase-schema-audit.sql`; it reads metadata only. It does not by itself test the deployed policy with test accounts.
3. If the phone already has MacroFit Health Sync, compare the signing certificate before testing an update. GitHub's debug certificate can differ between runs. Do not uninstall the existing app or reset Health Connect to work around a mismatch. For migration testing, install old and new builds signed with the same test key on an isolated Android profile/device.
4. On the Samsung, open MacroFit Health Sync, sign in with the dedicated test account, then tap **Grant Health Connect permission**. Confirm that the app appears in Health Connect's app permissions and is allowed to write nutrition. For the first smoke test, keep automatic sync off.
5. Sync one synthetic meal twice. Confirm Health Connect shows one copy, then edit and delete that meal and check both changes. Confirm Samsung Health can read and display the record separately; successful Health Connect writes do not prove Samsung Health imports them.
6. For migration on Android 14 or later, seed synthetic legacy copies including one absent from the current cloud journal. Refuse migration first and verify nothing changes. Approve migration for the same account and verify that replacements appear before legacy copies disappear, and that other apps’ records are untouched. Repeat after an interrupted sync. On Android 13 and earlier, old copies are not migrated; only begin sync on a profile known never to have synced with this app.
7. Sign out, verify automatic sync stops, and check the installation refuses to sync a different account over the same Health Connect profile. Sign-out retains synced records by design.

The web app keeps one editable local journal per browser profile. Cloud sync refuses to move a journal between accounts automatically. Use separate browser profiles if people share a computer.
