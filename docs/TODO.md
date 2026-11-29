# TODO

- [ ] Add OneDrive support for shared board folders. Verify that caregivers can publish and child devices can receive updates from a read-only shared folder.
  - Live Microsoft sign-in and browsing real OneDrive folders in the same Android picker as Google Drive were verified on the Samsung Galaxy M55. Remaining: verify live caregiver publication and child delivery from a read-only OneDrive folder. The child shared-folder flow still needs a replacement for the deprecated Microsoft Graph `sharedWithMe` API. [Microsoft Graph deprecation](https://learn.microsoft.com/en-us/graph/api/drive-sharedwithme)
- [ ] Verify that file uploads complete over mobile data with Wi-Fi turned off. If the device is offline, keep the upload pending and retry once a network is available.
  - The Drive backup worker accepts any connected network. The unit suite covers an offline backup and a newer backup queued during an upload. A live upload over mobile data still needs verification with a test Drive account.
