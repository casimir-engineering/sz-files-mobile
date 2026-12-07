// The Friends page SZ Files shows full screen: Shenzhen 3D's panel (apps/3d/src/friends, unchanged) on the whole
// page, or with #settings, Friends' part of Settings. The app drives it through window.szfHost: open a conversation
// (a notification's tap), hold files for a friend chosen next (Send to a friend), and the system Back button.
import "./bridge-android";
import { lazy, StrictMode, Suspense, useEffect, useState } from "react";
import { createRoot } from "react-dom/client";
import { friendsBridge } from "@friends/bridge";
import type { Outgoing } from "@friends/ListPage";
import type { OutgoingFile } from "@friends/drops";
import { pendingLink, pendingOpen, pendingShare, useFriendsStatus } from "@friends/status";
import "./host.css";

const FriendsPanel = lazy(() => import("@friends/FriendsPanel"));
const FriendsSettings = lazy(() =>
  import("@friends/FriendsPanel").then((module) => ({ default: module.FriendsSettings })),
);

declare global {
  interface Window {
    szfHost?: {
      open(conversationId: string | null): void;
      send(files: OutgoingFile[]): void;
      link(payload: string): void;
      /** "close" when the list is showing (the app leaves Friends), else "pop" after going back one page. */
      back(): string;
      theme(dark: boolean): void;
    };
  }
}

window.szfHost = {
  open: (conversationId) => pendingOpen.request({ conversation_id: conversationId }),
  send: (files) => pendingShare.request({ files, names: files.map((file) => file.display_name) }),
  link: (payload) => pendingLink.request(payload),
  back() {
    const panel = document.querySelector('[data-szfriends="dropdown"]');
    const dialog = document.querySelector(".szf-confirm, [role='alertdialog']");
    if (dialog) {
      window.dispatchEvent(new KeyboardEvent("keydown", { key: "Escape" }));
      return "pop";
    }
    if (!panel || panel.querySelector(".szf-list-page")) return "close";
    window.dispatchEvent(new KeyboardEvent("keydown", { key: "[", ctrlKey: true }));
    return "pop";
  },
  theme(dark) {
    if (dark) delete document.documentElement.dataset.theme;
    else document.documentElement.dataset.theme = "light";
  },
};

function Panel() {
  const status = useFriendsStatus();
  const bridge = friendsBridge();
  const [outgoing, setOutgoing] = useState<Outgoing | null>(null);
  const [link, setLink] = useState<string | null>(null);
  const [openAt, setOpenAt] = useState<{ conversation_id: string | null } | null>(null);
  useEffect(() => pendingShare.listen(setOutgoing), []);
  useEffect(() => pendingLink.listen(setLink), []);
  useEffect(
    () =>
      pendingOpen.listen((target) => {
        setOutgoing(null);
        setOpenAt(target);
      }),
    [],
  );
  // Files another app sent with "Send to a friend" in the system's share sheet: choose who receives them.
  const sharing = Boolean(bridge?.sharedFiles && status?.available && status.enabled);
  useEffect(() => {
    if (!sharing || !bridge?.sharedFiles) return;
    const take = bridge.sharedFiles;
    let looking = false;
    const look = async () => {
      if (looking || document.visibilityState !== "visible") return;
      looking = true;
      try {
        const files = await take();
        if (files.length) setOutgoing({ files, names: files.map((file) => file.display_name) });
      } catch {
        // Nothing shared could be read: nothing to send.
      } finally {
        looking = false;
      }
    };
    void look();
    document.addEventListener("visibilitychange", look);
    return () => document.removeEventListener("visibilitychange", look);
  }, [sharing, bridge]);
  if (!bridge || !status) return null;
  if (!status.available) return <p className="szf-host-note">Friends can't run on this device.</p>;
  return (
    <Suspense fallback={null}>
      <FriendsPanel
        bridge={bridge}
        status={status}
        outgoing={outgoing}
        link={link}
        openAt={openAt}
        onOpenAtDone={() => setOpenAt(null)}
        attach={null}
        onClose={() => {}}
        onOutgoingDone={() => setOutgoing(null)}
        onLinkDone={() => setLink(null)}
      />
    </Suspense>
  );
}

function Settings() {
  const status = useFriendsStatus();
  const bridge = friendsBridge();
  if (!bridge || !status?.available) return null;
  return (
    <Suspense fallback={null}>
      <FriendsSettings bridge={bridge} status={status} onEnabled={() => {}} />
    </Suspense>
  );
}

createRoot(document.getElementById("root")!).render(
  <StrictMode>{location.hash === "#settings" ? <Settings /> : <Panel />}</StrictMode>,
);
