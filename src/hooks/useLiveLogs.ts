import { useCallback, useRef, useState } from 'react';
import { NativeModules, Share } from 'react-native';
import { DialogTone } from '../components/ConfirmDialog';
import { LogFilterCategory } from '../screens/LogsScreen';
import { LiveLogItem } from '../types/xhermes';

const { XHermesModule } = NativeModules;

interface UseLiveLogsOptions {
  showToast: (msg: string) => void;
  showNotice: (title: string, message: string, tone?: DialogTone, highlightTag?: string) => void;
  t: (key: string, params?: Record<string, string | number>) => string;
  onStreamingChange?: (streaming: boolean) => void;
}

export function useLiveLogs({ showToast, showNotice, t, onStreamingChange }: UseLiveLogsOptions) {
  const [liveLogs, setLiveLogs] = useState<LiveLogItem[]>([]);
  const [logStreaming, setLogStreaming] = useState(false);
  const logStreamingRef = useRef(false);
  logStreamingRef.current = logStreaming;
  const onStreamingChangeRef = useRef(onStreamingChange);
  onStreamingChangeRef.current = onStreamingChange;
  const [logFilterCat, setLogFilterCat] = useState<LogFilterCategory>('all');
  const logSeqRef = useRef<number>(1);

  const appendLiveLog = useCallback((entry: LiveLogItem) => {
    const stamped: LiveLogItem = { ...entry, _uid: `log-${logSeqRef.current++}` };
    setLiveLogs(prev => {
      const next = prev.length >= 250 ? prev.slice(prev.length - 249) : prev;
      return [...next, stamped];
    });
  }, []);

  const hydrateRecentLogs = useCallback(async () => {
    try {
      if (XHermesModule?.getRecentLogs) {
        const raw = await XHermesModule.getRecentLogs(250);
        const parsed = JSON.parse(raw);
        if (Array.isArray(parsed) && parsed.length > 0) {
          setLiveLogs(
            parsed.map((item: LiveLogItem) => ({
              ...item,
              _uid: item._uid || `log-${logSeqRef.current++}`,
            })),
          );
        }
      }
    } catch {}
  }, []);

  const syncLogStreamState = useCallback(async () => {
    try {
      if (XHermesModule?.syncLogStreamState) {
        const running = Boolean(await XHermesModule.syncLogStreamState());
        const prev = logStreamingRef.current;
        setLogStreaming(running);
        if (running && !prev) {
          void hydrateRecentLogs();
        }
      }
    } catch {}
  }, [hydrateRecentLogs]);

  const handleToggleLogStream = useCallback(async () => {
    try {
      if (logStreaming) {
        if (XHermesModule?.stopLogStream) {
          await XHermesModule.stopLogStream();
        }
        setLogStreaming(false);
        onStreamingChangeRef.current?.(false);
        showToast(t('toast.logsStopped'));
      } else {
        if (!XHermesModule?.startLogStream) {
          throw new Error(t('notice.logsErrorMsg'));
        }
        const ok = await XHermesModule.startLogStream(null);
        if (!ok) {
          throw new Error(t('notice.logsErrorMsg'));
        }
        setLogStreaming(true);
        onStreamingChangeRef.current?.(true);
        showToast(t('toast.logsStarted'));
      }
    } catch (e: any) {
      showNotice(t('notice.logsErrorTitle'), e?.message || t('notice.logsErrorMsg'), 'danger');
    }
  }, [logStreaming, showToast, showNotice, t]);

  const handleClearLogs = useCallback(async () => {
    setLiveLogs([]);
    try {
      await XHermesModule?.clearRecentLogs?.();
    } catch {}
  }, []);

  const handleExportLogs = useCallback(async () => {
    if (liveLogs.length === 0) {
      showToast(t('toast.logsEmpty'));
      return;
    }
    const text = liveLogs
      .map(l => `[${l.timestamp || ''}] [${String(l.level).toUpperCase()}] [${l.tag}] ${l.message}`)
      .join('\n');
    try {
      await Share.share({ message: text, title: t('logs.shareTitle') });
    } catch {}
  }, [liveLogs, showToast, t]);

  return {
    liveLogs,
    logStreaming,
    logStreamingRef,
    setLogStreaming,
    logFilterCat,
    setLogFilterCat,
    appendLiveLog,
    hydrateRecentLogs,
    syncLogStreamState,
    handleToggleLogStream,
    handleClearLogs,
    handleExportLogs,
  };
}
