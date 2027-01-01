// SPDX-License-Identifier: GPL-3.0-or-later
package kr.co.iefriends.pcsx2;

import android.content.ContentResolver;
import android.content.Context;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.view.Surface;

/**
 * Ponte JNI verso il nucleo di ARMSX2 (libemucore.so). Nome del pacchetto e della classe, nomi e firme
 * dei metodi sono FISSATI nel codice C++ (native-lib.cpp: Java_kr_co_iefriends_pcsx2_NativeApp_*, e i
 * metodi statici che cerca con GetStaticMethodID): non vanno cambiati né offuscati.
 *
 * Al posto della NativeApp di ARMSX2 (che dipende da tutta la sua app) c'è questa, ridotta a quello che
 * usa il plugin. I metodi nativi non dichiarati qui restano nella libreria e basta; i callback invece
 * devono esserci TUTTI con la firma giusta: il C++ li cerca in initialize() senza pulire l'errore, e un
 * NoSuchMethodError pendente romperebbe il resto dell'inizializzazione.
 */
public final class NativeApp {
	static {
		System.loadLibrary("emucore");
	}

	private NativeApp() {}

	/** Contesto dell'applicazione, per i callback dei file (content://). Lo mette FunCenter2App. */
	private static volatile Context sContext;

	/** Chi riceve le notizie dal nucleo (partita in corso o ferma, vibrazione). Lo mette EmulatorService. */
	public interface Listener {
		/**
		 * Gioco fermo o ripartito. All'avvio la macchina nasce in pausa e passa subito a "in corso":
		 * il primo false dopo runVMThread = gioco partito.
		 */
		void onPaused(boolean paused);

		void onRumble(int pad, int large, int small);
	}

	private static volatile Listener sListener;

	public static void setContext(Context context) { sContext = context.getApplicationContext(); }

	public static void setListener(Listener l) { sListener = l; }

	// ---- Chiamate al nucleo

	/** Una volta per processo: cartella dei dati (memory card, salvataggi, impostazioni), del BIOS, privata. */
	public static native void initialize(String path, String biosFolder, String privateDir, int apiVer);

	/** Impostazione nel livello di base; tipo "bool", "int", "float" o "string". Valgono dopo commitSettings(). */
	public static native void setSetting(String section, String key, String type, String value);

	public static native void commitSettings();

	public static native void renderVulkan();

	/** Proporzioni, anche a gioco avviato: indice di AspectRatioNames del nucleo (1 = Auto 4:3/3:2, 3 = 16:9). */
	public static native void setAspectRatio(int type);

	/** Proporzioni durante i filmati (0 = come il resto, 1 = Auto 4:3/3:2). */
	public static native void setFmvAspectRatio(int type);

	/** Risoluzione interna (moltiplicatore di quella della PS2): nel livello di base e subito nel GS, anche a gioco avviato. */
	public static native void renderUpscalemultiplier(float value);

	/** Avviso "software libero" per 10 s all'avvio del gioco (acceso di serie). */
	public static native void setFreeSoftwareNotice(boolean show);

	/** Driver Vulkan personalizzato (Turnip) per la prossima partita; quattro stringhe vuote = quello di sistema. */
	public static native void setCustomVulkanDriver(String driverDir, String driverName, String redirectDir, String hookLibDir);

	/** Finestra su cui disegnare (nuova o ridimensionata). Per toglierla: onNativeSurfaceDestroyed(). */
	public static native void onNativeSurfaceChanged(Surface surface, int w, int h);

	public static native void onNativeSurfaceDestroyed();

	/** Blocca il thread che la chiama per tutta la partita (ci gira la CPU emulata). */
	public static native boolean runVMThread(String path);

	public static native void pause();

	public static native void resume();

	/** Chiude la partita (aspetta fino a ~5 s): poi runVMThread ritorna. Solo con hasActiveVM(). */
	public static native void shutdown();

	public static native boolean hasActiveVM();

	/** Applicazione (qui: la TV) non visibile: ferma il gioco e l'audio. */
	public static native void setAppBackgrounded(boolean backgrounded);

	public static native String getLastBootError();

	/** Tasto o mezza levetta del DualShock 2 sulla porta [port]: codici in FunCenter2Api.BTN_* e 110-123. */
	public static native void setPadButtonForPort(int port, int index, int range, boolean iskeypressed);

	public static native boolean saveStateToSlot(int slot);

	public static native boolean loadStateFromSlot(int slot);

	/** "titolo|seriale|SERIALE (CRC)" leggendo il disco, "" se non riconosciuto. Lento: non dal thread principale. */
	public static native String getGameTitle(String path);

	// ---- Chiamati dal nucleo (firme fisse: vedi native-lib.cpp, initialize)

	/** Dal thread della CPU emulata, senza controllo delle eccezioni nel C++: non deve lanciarne. */
	public static void vmSetPaused(boolean paused) {
		Listener l = sListener;
		if (l == null) return;
		try {
			l.onPaused(paused);
		} catch (Throwable ignored) {}
	}

	public static void onDiscProgramStarted(String serial) {}

	public static void onStateLoaded() {}

	/** Motori del DualShock 2 del giocatore [pad] (0 = porta 1), 0-255. Dal thread dell'IOP: niente eccezioni. */
	public static void onPadRumble(int pad, int largeMotor, int smallMotor) {
		Listener l = sListener;
		if (l == null) return;
		try {
			l.onRumble(pad, largeMotor, smallMotor);
		} catch (Throwable ignored) {}
	}

	public static void playSound(String path) {}

	public static void onAutoTuneCommitted(String serial, String section, String key, String value) {}

	public static void onAutoTuneDisplayScale(int value) {}

	public static void onEyeToyCameraWanted() {}

	public static String[] findSiblingChds(String uriString) {
		Context context = sContext;
		return context != null ? ContentChdFiles.findSiblings(context.getContentResolver(), Uri.parse(uriString)) : new String[0];
	}

	/** Giochi nelle cartelle scelte col selettore (content://): descrittore aperto in lettura, o -errno. */
	public static int openContentUri(String uriString) {
		Context context = sContext;
		if (context != null) {
			ContentResolver resolver = context.getContentResolver();
			try {
				ParcelFileDescriptor pfd = resolver.openFileDescriptor(Uri.parse(uriString), "r");
				if (pfd != null) return pfd.detachFd();
			} catch (SecurityException denied) {
				return -android.system.OsConstants.EACCES;
			} catch (java.io.FileNotFoundException unavailable) {
				return -android.system.OsConstants.ENOENT;
			} catch (Exception ignored) {}
		}
		return -android.system.OsConstants.EIO;
	}

	/** Ripiego di mkdir del nucleo (come in ARMSX2): true se la cartella c'è dopo la chiamata. */
	public static boolean createDirectoryPath(String path) {
		if (path == null || path.isEmpty()) return false;
		try {
			java.io.File dir = new java.io.File(path);
			if (dir.isDirectory()) return true;
			dir.mkdirs();
			return dir.isDirectory();
		} catch (Throwable t) {
			return false;
		}
	}

	/** Ripiego di fopen in scrittura del nucleo (come in ARMSX2): true se il file c'è dopo la chiamata. */
	public static boolean createFilePath(String path) {
		if (path == null || path.isEmpty()) return false;
		try {
			java.io.File file = new java.io.File(path);
			if (file.isFile()) return true;
			java.io.File parent = file.getParentFile();
			if (parent != null && !parent.isDirectory()) parent.mkdirs();
			return file.createNewFile() || file.isFile();
		} catch (Throwable t) {
			return false;
		}
	}
}
