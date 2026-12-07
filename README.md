# Lemon DeepLink Android SDK

Native Kotlin SDK for Lemon DeepLink.

The Android SDK provides app-link handling, Google Play Install Referrer integration, installation registration, deferred-link resolution and typed lifecycle events.

The SDK returns resolved link data to the host application. It does not impose a navigation framework or decide how the host app routes users.

Deferred resolution must be asynchronous and must never block application startup. Matching requests use opaque references and server-side validation.

Status: initial repository setup; implementation pending.