# TODO

- [x] Create and select a OneDrive folder directly from the Android picker. Verified on the Galaxy M55 by creating `MyAACApp OneDrive Test` and publishing TEST revision 31 to it.
- [x] Verify OneDrive delivery through the child-device Shared link setup. The S24 connected to `MyAACApp OneDrive Test` and applied TEST revision 31 with the same archive as the M55.
- [x] Open child OneDrive setup directly on Shared link and support pasting and opening a copied folder link. This replaces browsing through the deprecated Microsoft Graph `sharedWithMe` API. [Microsoft Graph deprecation](https://learn.microsoft.com/en-us/graph/api/drive-sharedwithme)
- [ ] Verify the OneDrive flow with an explicitly view-only share.
- [x] Verify that a Google Drive upload stays pending offline and completes when connectivity returns. Passed in live testing.
- [ ] Keep OneDrive board publications pending offline and retry when connectivity returns. On the Galaxy M55, reconnecting mobile data after an offline publish attempt left the revision at 30. Manually pressing Publish again with Wi-Fi off succeeded and produced revision 31.
- [ ] After OneDrive folder creation and offline upload testing, replace the fixed caregiver settings PIN with a PIN each caregiver sets on their device. Keep the long press to open settings, limit repeated guesses, and relock when the caregiver returns to the communication board. Let caregivers reset a forgotten PIN using the device credential when available, while keeping the communication board accessible throughout.
