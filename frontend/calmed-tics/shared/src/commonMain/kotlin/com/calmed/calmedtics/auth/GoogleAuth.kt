package com.calmed.calmedtics.auth

expect suspend fun getGoogleIdToken(): String

// The platform has already presented a remedy, or the user dismissed sign-in.
internal class GoogleSignInHandled : Exception()
