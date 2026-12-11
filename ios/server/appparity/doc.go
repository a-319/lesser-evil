// Package appparity holds the tests that keep the iPhone app (ios/app) in step with the
// Android app, the way the server's own tests keep the server in step. They read the Swift
// sources as text - there is no Swift compiler where they run - and fail when an Android
// restriction, enum or template has not been ported, or when the app names a string that
// neither the Android texts nor its own have.
package appparity
