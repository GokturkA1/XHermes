import { MutableRefObject, useCallback, useState } from 'react';
import { IS_FDROID } from '../constants/buildFlags';
import { compareSemver } from '../constants/defaults';
import { AppVersionInfo, UpdateCheckState } from '../types/xhermes';

export async function fetchWithTimeout(
  url: string,
  init: RequestInit,
  timeoutMs = 12000,
): Promise<Response> {
  const controller = typeof AbortController !== 'undefined' ? new AbortController() : null;
  const timer = controller ? setTimeout(() => controller.abort(), timeoutMs) : null;
  try {
    return await fetch(url, controller ? { ...init, signal: controller.signal } : init);
  } finally {
    if (timer) clearTimeout(timer);
  }
}

interface UseUpdateCheckerOptions {
  appVersionRef: MutableRefObject<AppVersionInfo>;
  showToast: (msg: string) => void;
  t: (key: string, params?: Record<string, string | number>) => string;
}

export function useUpdateChecker({ appVersionRef, showToast, t }: UseUpdateCheckerOptions) {
  const [updateCheck, setUpdateCheck] = useState<UpdateCheckState>({ checking: false });
  const [updateBannerDismissed, setUpdateBannerDismissed] = useState(IS_FDROID);

  const handleCheckForUpdates = useCallback(
    async (silent = false, currentVersionOverride?: string) => {
      if (IS_FDROID) return;
      if (!silent) setUpdateCheck({ checking: true, error: null });
      try {
        const res = await fetchWithTimeout(
          'https://api.github.com/repos/GokturkA1/XHermes/releases/latest',
          { headers: { Accept: 'application/vnd.github+json' } },
        );
        if (!res.ok) throw new Error(`GitHub API HTTP ${res.status}`);
        const data = await res.json();
        const latestTag = String(data.tag_name || '').replace(/^v/i, '');
        const releaseUrl = String(data.html_url || 'https://github.com/GokturkA1/XHermes/releases');
        const currentVer = currentVersionOverride || appVersionRef.current.versionName;
        const hasUpdate = latestTag ? compareSemver(latestTag, currentVer) > 0 : false;
        setUpdateCheck({
          checking: false,
          latestVersion: latestTag,
          releaseUrl,
          hasUpdate,
          error: null,
        });
        if (hasUpdate) {
          setUpdateBannerDismissed(false);
          if (!silent) showToast(t('toast.updateAvailable', { version: latestTag }));
        } else if (!silent) {
          showToast(t('toast.upToDate'));
        }
      } catch (e: any) {
        if (!silent) {
          setUpdateCheck({
            checking: false,
            error: e?.message || t('notice.updateCheckFailed'),
          });
        }
      }
    },
    [appVersionRef, showToast, t],
  );

  return {
    updateCheck,
    updateBannerDismissed,
    setUpdateBannerDismissed,
    handleCheckForUpdates,
  };
}
