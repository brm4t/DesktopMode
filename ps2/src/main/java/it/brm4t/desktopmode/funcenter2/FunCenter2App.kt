// SPDX-License-Identifier: GPL-3.0-or-later
package it.brm4t.desktopmode.funcenter2

import android.app.Application

/**
 * Applicazione del plugin. Il nucleo (libemucore, decine di MB) si carica solo quando serve
 * (Core.ensure: elenco dei giochi o partita), non a ogni avvio del processo (impostazioni).
 */
class FunCenter2App : Application()
