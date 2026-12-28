// SPDX-License-Identifier: GPL-3.0-or-later
package it.brm4t.desktopmode.moonlight

import android.view.KeyEvent

/**
 * Tasti di Android → codici Windows (Virtual Key) che Sunshine si aspetta. I codici di Android dei
 * tasti fisici seguono la posizione sulla tastiera, come i VK di una tastiera americana: la
 * disposizione italiana la applica poi Windows sul PC.
 */
object KeyMap {
    private val table: Map<Int, Int> = buildMap {
        for (i in 0..25) put(KeyEvent.KEYCODE_A + i, 0x41 + i)
        for (i in 0..9) put(KeyEvent.KEYCODE_0 + i, 0x30 + i)
        for (i in 0..11) put(KeyEvent.KEYCODE_F1 + i, 0x70 + i)
        for (i in 0..9) put(KeyEvent.KEYCODE_NUMPAD_0 + i, 0x60 + i)
        put(KeyEvent.KEYCODE_ENTER, 0x0D)
        put(KeyEvent.KEYCODE_NUMPAD_ENTER, 0x0D)
        put(KeyEvent.KEYCODE_ESCAPE, 0x1B)
        put(KeyEvent.KEYCODE_DEL, 0x08)
        put(KeyEvent.KEYCODE_FORWARD_DEL, 0x2E)
        put(KeyEvent.KEYCODE_TAB, 0x09)
        put(KeyEvent.KEYCODE_SPACE, 0x20)
        put(KeyEvent.KEYCODE_DPAD_LEFT, 0x25)
        put(KeyEvent.KEYCODE_DPAD_UP, 0x26)
        put(KeyEvent.KEYCODE_DPAD_RIGHT, 0x27)
        put(KeyEvent.KEYCODE_DPAD_DOWN, 0x28)
        put(KeyEvent.KEYCODE_MOVE_HOME, 0x24)
        put(KeyEvent.KEYCODE_MOVE_END, 0x23)
        put(KeyEvent.KEYCODE_PAGE_UP, 0x21)
        put(KeyEvent.KEYCODE_PAGE_DOWN, 0x22)
        put(KeyEvent.KEYCODE_INSERT, 0x2D)
        put(KeyEvent.KEYCODE_SHIFT_LEFT, 0xA0)
        put(KeyEvent.KEYCODE_SHIFT_RIGHT, 0xA1)
        put(KeyEvent.KEYCODE_CTRL_LEFT, 0xA2)
        put(KeyEvent.KEYCODE_CTRL_RIGHT, 0xA3)
        put(KeyEvent.KEYCODE_ALT_LEFT, 0xA4)
        put(KeyEvent.KEYCODE_ALT_RIGHT, 0xA5)
        put(KeyEvent.KEYCODE_META_LEFT, 0x5B)
        put(KeyEvent.KEYCODE_META_RIGHT, 0x5C)
        put(KeyEvent.KEYCODE_MENU, 0x5D)
        put(KeyEvent.KEYCODE_CAPS_LOCK, 0x14)
        put(KeyEvent.KEYCODE_NUM_LOCK, 0x90)
        put(KeyEvent.KEYCODE_SCROLL_LOCK, 0x91)
        put(KeyEvent.KEYCODE_SYSRQ, 0x2C)
        put(KeyEvent.KEYCODE_BREAK, 0x13)
        put(KeyEvent.KEYCODE_GRAVE, 0xC0)
        put(KeyEvent.KEYCODE_MINUS, 0xBD)
        put(KeyEvent.KEYCODE_EQUALS, 0xBB)
        put(KeyEvent.KEYCODE_LEFT_BRACKET, 0xDB)
        put(KeyEvent.KEYCODE_RIGHT_BRACKET, 0xDD)
        put(KeyEvent.KEYCODE_BACKSLASH, 0xDC)
        put(KeyEvent.KEYCODE_SEMICOLON, 0xBA)
        put(KeyEvent.KEYCODE_APOSTROPHE, 0xDE)
        put(KeyEvent.KEYCODE_COMMA, 0xBC)
        put(KeyEvent.KEYCODE_PERIOD, 0xBE)
        put(KeyEvent.KEYCODE_SLASH, 0xBF)
        put(KeyEvent.KEYCODE_NUMPAD_DIVIDE, 0x6F)
        put(KeyEvent.KEYCODE_NUMPAD_MULTIPLY, 0x6A)
        put(KeyEvent.KEYCODE_NUMPAD_SUBTRACT, 0x6D)
        put(KeyEvent.KEYCODE_NUMPAD_ADD, 0x6B)
        put(KeyEvent.KEYCODE_NUMPAD_DOT, 0x6E)
        put(KeyEvent.KEYCODE_VOLUME_MUTE, 0xAD)
        put(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, 0xB3)
        put(KeyEvent.KEYCODE_MEDIA_NEXT, 0xB0)
        put(KeyEvent.KEYCODE_MEDIA_PREVIOUS, 0xB1)
    }

    /** Codice VK per Sunshine, o null se il tasto non ha un equivalente. */
    fun vk(keyCode: Int): Int? = table[keyCode]

    /** Modificatori di Moonlight dallo stato dei tasti di Android. */
    fun modifiers(metaState: Int): Int {
        var m = 0
        if (metaState and KeyEvent.META_SHIFT_ON != 0) m = m or MoonBridge.MODIFIER_SHIFT
        if (metaState and KeyEvent.META_CTRL_ON != 0) m = m or MoonBridge.MODIFIER_CTRL
        if (metaState and KeyEvent.META_ALT_ON != 0) m = m or MoonBridge.MODIFIER_ALT
        if (metaState and KeyEvent.META_META_ON != 0) m = m or MoonBridge.MODIFIER_META
        return m
    }
}
