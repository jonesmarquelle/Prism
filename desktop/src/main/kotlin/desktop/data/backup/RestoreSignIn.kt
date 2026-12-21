package desktop.data.backup

import desktop.signin.SignIn
import desktop.signin.SignInStore

/**
 * A restored backup's Accounts part put in place ([PendingRestore.Result.Done.accounts], tagged the phone's way): its
 * YouTube Music sign-in, sealed like any other (desktop.signin.SignInStore: never in the settings file), or, when the
 * backup was made signed out, signed out, as the phone's restore does. A sign-in that doesn't check out leaves this
 * computer's as it is.
 */
fun restoreSignIn(store: SignInStore, tagged: Map<String, String>) {
    val values = SignIn.untag(tagged)
    if (values["cookie"].isNullOrBlank()) store.signOut() else store.signInFrom(values)
}
