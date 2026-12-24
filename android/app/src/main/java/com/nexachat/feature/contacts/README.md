# feature.contacts — `package com.nexachat.feature.contacts`

Contents:

- `ContactsFragment` / `ContactsViewModel` — known contacts, add-by-phone or email
  (`AddContactInputDetector`, `SelfContactGuard`), and contact detail actions
- `UserSearchFragment` - user discovery by phone or name prefix
- `adapter/` - `ContactListAdapter`, `UserSearchAdapter`
- `ContactAliasDialog` - shared alias editor (set or clear the private owner alias)
- `ContactDirectoryViewModel` - session contact directory used by Inbox, Chat and the
  profile sheet to resolve aliases from the shared contacts cache
