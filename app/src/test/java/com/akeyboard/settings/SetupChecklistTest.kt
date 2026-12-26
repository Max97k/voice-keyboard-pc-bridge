// Copyright 2026 Max97k
// SPDX-License-Identifier: Apache-2.0
package com.akeyboard.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SetupChecklistTest {

    @Test
    fun `isSetupComplete returns false when any condition is missing`() {
        assertFalse(isSetupComplete(hasKey = false, overlayGranted = false, micGranted = false))
        assertFalse(isSetupComplete(hasKey = false, overlayGranted = true, micGranted = true))
        assertFalse(isSetupComplete(hasKey = true, overlayGranted = false, micGranted = true))
        assertFalse(isSetupComplete(hasKey = true, overlayGranted = true, micGranted = false))
    }

    @Test
    fun `isSetupComplete returns true only when all three conditions are met`() {
        assertTrue(isSetupComplete(hasKey = true, overlayGranted = true, micGranted = true))
    }

    @Test
    fun `AI Studio API key URL matches expected endpoint`() {
        assertEquals("https://aistudio.google.com/apikey", AI_STUDIO_API_KEY_URL)
    }

    @Test
    fun `shouldShowPermissionsSection hides only when mic and overlay are both granted`() {
        assertTrue(shouldShowPermissionsSection(micGranted = false, overlayGranted = false))
        assertTrue(shouldShowPermissionsSection(micGranted = true, overlayGranted = false))
        assertTrue(shouldShowPermissionsSection(micGranted = false, overlayGranted = true))
        assertFalse(shouldShowPermissionsSection(micGranted = true, overlayGranted = true))
    }

    @Test
    fun `shouldExpandApiKeyEditor collapses when key stored and healthy unless user expands`() {
        assertTrue(shouldExpandApiKeyEditor(hasStoredKey = false, userExpanded = false, keyStatus = KeyValidationStatus.Idle))
        assertFalse(shouldExpandApiKeyEditor(hasStoredKey = true, userExpanded = false, keyStatus = KeyValidationStatus.Idle))
        assertFalse(shouldExpandApiKeyEditor(hasStoredKey = true, userExpanded = false, keyStatus = KeyValidationStatus.Valid(3)))
        assertTrue(shouldExpandApiKeyEditor(hasStoredKey = true, userExpanded = true, keyStatus = KeyValidationStatus.Idle))
        assertTrue(shouldExpandApiKeyEditor(hasStoredKey = true, userExpanded = false, keyStatus = KeyValidationStatus.InvalidKey))
        assertTrue(shouldExpandApiKeyEditor(hasStoredKey = true, userExpanded = false, keyStatus = KeyValidationStatus.NetworkError))
        assertTrue(shouldExpandApiKeyEditor(hasStoredKey = true, userExpanded = false, keyStatus = KeyValidationStatus.Validating))
    }
}
