# TODO

- [ ] Add OneDrive support for shared board folders. Verify that caregivers can publish and child devices can receive updates from a read-only shared folder.
  - After signing in to OneDrive on the Samsung Galaxy M55, OneDrive appeared in Android’s ZIP file picker but was unavailable in the folder picker used for board sharing. For direct integration, register `com.kon.myaacapp` with Microsoft Entra and connect shared folders through Microsoft Graph. [Android registration](https://learn.microsoft.com/en-us/entra/identity-platform/quickstart-mobile-app-sign-in)
- [ ] Verify that file uploads complete over mobile data with Wi-Fi turned off. If the device is offline, keep the upload pending and retry once a network is available.
  - The Drive backup worker accepts any connected network. The unit suite covers an offline backup and a newer backup queued during an upload. A live upload over mobile data still needs verification with a test Drive account.
