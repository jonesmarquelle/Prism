package desktop.signin

import com.prism.music.R
import com.prism.music.tr

/**
 * The sign-in page's words, resolved from `desktop_strings.xml` and the phone's `strings.xml`.
 * Some are also said to the phone over Prism Connect: those show on the phone as they are.
 */
object SignInStrings {
    val SIGN_IN: String get() = tr(R.string.sign_in)
    val TITLE: String get() = tr(R.string.d_signin_title)
    val INTRO: String get() = tr(R.string.d_signin_intro)

    val FROM_PHONE: String get() = tr(R.string.d_signin_from_phone)
    val FROM_PHONE_HOW: String get() = tr(R.string.d_signin_from_phone_how_2)
    val OR_ENTER: String get() = tr(R.string.d_signin_or_enter)
    val LINK: String get() = tr(R.string.d_signin_link)
    val COPY_LINK: String get() = tr(R.string.copy_link)
    val COPIED: String get() = tr(R.string.copied)
    val PHONE_VERSION: String get() = tr(R.string.d_signin_phone_version)
    val NO_NETWORK: String get() = tr(R.string.d_signin_no_network)
    val PORT_BUSY: String get() = tr(R.string.d_signin_port_busy)
    val WAITING: String get() = tr(R.string.d_signin_waiting)
    val PAIRED_WITH: String get() = tr(R.string.d_signin_paired_with)
    /** Paired for sync alone (a signed-out phone scanned the QR, or one typed the code): no sign-in is coming. */
    val PAIRED_FOR_SYNC: String get() = tr(R.string.d_signin_paired_sync)

    val FROM_BACKUP: String get() = tr(R.string.d_signin_from_backup)
    val FROM_BACKUP_HOW: String get() = tr(R.string.d_signin_from_backup_how)
    val CHOOSE_FILE: String get() = tr(R.string.d_signin_choose_file)
    val PICK_TITLE: String get() = tr(R.string.d_signin_pick_title)
    val NO_SIGN_IN: String get() = tr(R.string.d_signin_no_sign_in)
    val NOT_A_BACKUP: String get() = tr(R.string.d_signin_not_a_backup)
    val COULD_NOT_SAVE: String get() = tr(R.string.d_signin_could_not_save)

    val SIGNED_IN: String get() = tr(R.string.d_signin_signed_in)
    val SIGNED_IN_AS: String get() = tr(R.string.d_signin_signed_in_as)
    val SIGN_OUT: String get() = tr(R.string.sign_out)
    val SIGN_OUT_NOTE: String get() = tr(R.string.d_signin_sign_out_note)
    val ACCOUNT: String get() = tr(R.string.your_account)
    val SIGN_OUT_AND_FORGET: String get() = tr(R.string.d_signin_sign_out_and_forget)
    val SIGN_OUT_FAILED: String get() = tr(R.string.d_signin_sign_out_failed)
    val LINK_STOPPED: String get() = tr(R.string.d_signin_link_stopped)

    val PAIRED_PHONES: String get() = tr(R.string.d_signin_paired_phones)
    val PAIRED_PHONES_NOTE: String get() = tr(R.string.d_signin_paired_phones_note)
    val FORGET: String get() = tr(R.string.d_signin_forget)

    val SWITCH_TITLE: String get() = tr(R.string.d_signin_switch_title)
    /** %1$s the phone, %2$s the account it sends, %3$s the one signed in here. */
    val SWITCH_ASK: String get() = tr(R.string.d_signin_switch_ask)
    val SWITCH_YES: String get() = tr(R.string.switch_text)
    val SWITCH_NO: String get() = tr(R.string.d_signin_switch_no)
    val ANOTHER_ACCOUNT: String get() = tr(R.string.d_signin_another_account)

    // Said to the phone (shown there as they are).
    /** A phone whose Prism can't send a sign-in to a computer yet (it says no kind in its hello). */
    val PHONE_TOO_OLD: String get() = tr(R.string.d_signin_phone_too_old)
    val ONLY_SIGN_IN: String get() = tr(R.string.d_signin_only_sign_in)
    val NOT_PAIRING: String get() = tr(R.string.d_signin_not_pairing)
    val TOO_MANY_TRIES: String get() = tr(R.string.d_signin_too_many_tries)
    val CODE_DIDNT_MATCH: String get() = tr(R.string.d_signin_code_didnt_match)
    val NOT_PAIRED_ANY_MORE: String get() = tr(R.string.d_signin_not_paired_any_more)
    val SIGNED_IN_FROM: String get() = tr(R.string.d_signin_signed_in_from)
    val ONLY_PHONE: String get() = tr(R.string.d_signin_only_phone)
    val PAIRING_BUSY: String get() = tr(R.string.d_signin_pairing_busy)
    val SWITCH_DECLINED: String get() = tr(R.string.d_signin_switch_declined)
}
