package desktop.signin

import desktop.data.LibraryActions

/** What a change of sign-in is, for what belongs to the account (its likes). */
enum class AccountChange {
    /** Nothing that matters: the same account (its name or ids filled in, a fresh cookie for it), or still signed out. */
    NONE,
    SIGNED_IN,
    SIGNED_OUT,
    /** Another account (or another channel of the same one), straight from the last. */
    SWITCHED;

    companion object {
        /**
         * The same session (cookie) is the same account unless its channel ([SignIn.authUser], or a data sync id both
         * know) changed; another cookie is the same account only when [SignIn.sameAccount] says so (not knowing counts
         * as another, as when a phone signs this computer in).
         */
        fun of(previous: SignIn?, now: SignIn?): AccountChange = when {
            previous == null && now == null -> NONE
            now == null -> SIGNED_OUT
            previous == null -> SIGNED_IN
            previous.cookie == now.cookie -> {
                val channelChanged = previous.authUser != now.authUser ||
                    (previous.dataSyncId.isNotBlank() && now.dataSyncId.isNotBlank() && previous.dataSyncId != now.dataSyncId)
                if (channelChanged) SWITCHED else NONE
            }
            SignIn.sameAccount(previous, now) -> NONE
            else -> SWITCHED
        }
    }
}

/**
 * The likes follow the sign-in, the phone's way: signed out, the likes waiting to land are forgotten
 * ([LibraryActions.forgetAccount]); signed in to another account straight from the last, the last one's likes go
 * ([LibraryActions.switchAccount]). Done as the change happens, so a like made while signed out (after the sign-out)
 * still waits for the next sign-in. The sync itself follows [SignInController.account] (the shell).
 */
fun SignInController.followLikes(likes: LibraryActions) = onAccountChange { previous, now ->
    when (AccountChange.of(previous, now)) {
        AccountChange.SIGNED_OUT -> likes.forgetAccount()
        AccountChange.SWITCHED -> likes.switchAccount()
        AccountChange.SIGNED_IN, AccountChange.NONE -> Unit
    }
}
