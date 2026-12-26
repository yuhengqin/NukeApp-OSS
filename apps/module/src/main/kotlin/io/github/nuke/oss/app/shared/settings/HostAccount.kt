package io.github.nuke.oss.app.shared.settings

// The host account service must be read on the host main thread.
internal sealed interface HostAccount {
    // No answer: the service is missing or failed, or the account changed while it was read.
    data object Unavailable : HostAccount

    data object SignedOut : HostAccount

    // The nickname is blank until the host loads this account's profile.
    data class SignedIn(val userId: String, val nickname: String) : HostAccount
}

// Keep a known nickname only while the host is still loading the same account.
internal fun HostAccount.refreshedBy(next: HostAccount): HostAccount = when (next) {
    HostAccount.Unavailable -> this
    HostAccount.SignedOut -> next
    is HostAccount.SignedIn -> if (this is HostAccount.SignedIn && userId == next.userId && next.nickname.isBlank()) this else next
}
