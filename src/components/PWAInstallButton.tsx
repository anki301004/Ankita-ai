import React, { useState } from "react";
import { Download, Smartphone, X } from "lucide-react";
import { usePWAInstall } from "../hooks/usePWAInstall";

interface PWAInstallButtonProps {
  compact?: boolean;
  fullWidth?: boolean;
}

export function PWAInstallButton({
  compact = false,
  fullWidth = false,
}: PWAInstallButtonProps) {
  const { isInstallable, isInstalled, isIOS, install } = usePWAInstall();
  const [showGuide, setShowGuide] = useState(false);

  if (isInstalled) {
    return null;
  }

  const handleClick = () => {
    if (isInstallable) {
      void install();
    } else {
      setShowGuide(true);
    }
  };

  // Show native install prompt on Chrome/Edge/Android, or helpful guide on iOS/desktop browsers
  if (!isInstallable && !isIOS && compact) {
    return null;
  }

  return (
    <>
      <button
        type="button"
        onClick={handleClick}
        title="Install Ankita as an app on this device"
        className={`inline-flex min-h-[38px] items-center justify-center gap-1.5 whitespace-nowrap rounded-lg px-2.5 text-xs font-medium transition-colors ${
          fullWidth
            ? "w-full justify-start text-[#525C6E] hover:bg-[#F6F7F9] hover:text-[#141923] dark:text-[#93A0B4] dark:hover:bg-[#1D2530] dark:hover:text-[#E8EEF5]"
            : "border border-[#DDE2E8] bg-white text-[#141923] hover:border-[#0F5C6E] dark:border-[#283140] dark:bg-[#0D1117] dark:text-[#E8EEF5]"
        }`}
      >
        {isInstallable ? (
          <Download className="h-3.5 w-3.5 shrink-0 text-[#0F5C6E] dark:text-[#38A3B8]" />
        ) : (
          <Smartphone className="h-3.5 w-3.5 shrink-0 text-[#0F5C6E] dark:text-[#38A3B8]" />
        )}
        <span>{compact ? "Install" : "Install on device"}</span>
      </button>

      {showGuide && (
        <div
          role="dialog"
          aria-modal="true"
          aria-label="Install Ankita app guide"
          className="fixed inset-0 z-[70] flex items-center justify-center bg-black/50 p-4"
        >
          <div className="w-full max-w-sm rounded-2xl border border-[#DDE2E8] bg-white p-5 shadow-2xl dark:border-[#283140] dark:bg-[#151B23]">
            <div className="flex items-start justify-between gap-2">
              <h3 className="font-display text-base font-semibold text-[#141923] dark:text-[#E8EEF5]">
                Install ANKITA on {isIOS ? "iPhone / iPad" : "any device"}
              </h3>
              <button
                type="button"
                onClick={() => setShowGuide(false)}
                aria-label="Close install guide"
                className="flex h-8 w-8 items-center justify-center rounded-lg text-[#525C6E] hover:bg-[#EDF0F4] dark:text-[#93A0B4] dark:hover:bg-[#1D2530]"
              >
                <X className="h-4 w-4" />
              </button>
            </div>
            {isIOS ? (
              <ol className="mt-3 space-y-2 text-xs leading-relaxed text-[#525C6E] dark:text-[#93A0B4]">
                <li>1. Tap the <strong>Share</strong> button in Safari.</li>
                <li>2. Scroll down and choose <strong>Add to Home Screen</strong>.</li>
                <li>3. Open Ankita from your home screen for full-screen voice mode.</li>
              </ol>
            ) : (
              <ol className="mt-3 space-y-2 text-xs leading-relaxed text-[#525C6E] dark:text-[#93A0B4]">
                <li>1. Open this app in Chrome, Edge, or Android browser.</li>
                <li>2. Tap the browser menu (⋮) and choose <strong>Install app</strong> or <strong>Add to Home Screen</strong>.</li>
                <li>3. For one-press launch on Android, assign Ankita&apos;s shortcut to your home screen or quick tile.</li>
              </ol>
            )}
            <p className="mt-3 rounded-xl bg-[#F6F7F9] px-3 py-2 text-[11px] leading-relaxed text-[#525C6E] dark:bg-[#0D1117] dark:text-[#93A0B4]">
              Tip: Wake word <strong>&ldquo;Ankita&rdquo;</strong> listens while the app is open on screen.
              Phones restrict background always-on mic listening for web apps (only OS assistants like Google Assistant can run when the screen is locked).
            </p>
            <button
              type="button"
              onClick={() => setShowGuide(false)}
              className="mt-4 min-h-[40px] w-full rounded-xl bg-[#0F5C6E] text-xs font-semibold text-white hover:bg-[#0B4654] dark:bg-[#38A3B8] dark:text-[#0B1117]"
            >
              Got it
            </button>
          </div>
        </div>
      )}
    </>
  );
}
