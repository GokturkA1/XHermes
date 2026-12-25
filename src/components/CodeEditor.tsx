import React, { useEffect, useMemo, useRef, useState } from 'react';
import {
  KeyboardAvoidingView,
  Modal,
  Platform,
  ScrollView,
  StatusBar,
  StyleSheet,
  Text,
  TextInput,
  TouchableOpacity,
  View,
} from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { KEYBOARD_AVOIDING_BEHAVIOR } from '../hooks/useKeyboardState';
import { useI18n } from '../i18n';
import { TOKEN_COLORS, tokenizeJavaScript } from '../utils/jsHighlighter';

interface CodeEditorProps {
  value: string;
  onChangeText: (text: string) => void;
  placeholder?: string;
  minHeight?: number;
  title?: string;
  onSave?: () => void;
}

const SNIPPETS = [
  { label: 'Tab', insert: '  ', cursorOffset: 2 },
  { label: '{ }', insert: '{}', cursorOffset: 1 },
  { label: '( )', insert: '()', cursorOffset: 1 },
  { label: '[ ]', insert: '[]', cursorOffset: 1 },
  { label: '=>', insert: ' => ', cursorOffset: 4 },
  { label: '""', insert: '""', cursorOffset: 1 },
  { label: ';', insert: ';', cursorOffset: 1 },
  { label: 'log', insert: 'console.log();', cursorOffset: 12 },
];

const MONO_FONT = Platform.select({ android: 'monospace', ios: 'Menlo', default: 'monospace' });
const LINE_HEIGHT = 20;
const FONT_SIZE = 13;
const HIGHLIGHT_CHAR_LIMIT = 18000;
const HIGHLIGHT_TOKEN_LIMIT = 1500;

export const CodeEditor: React.FC<CodeEditorProps> = ({
  value,
  onChangeText,
  placeholder,
  minHeight = 260,
  title,
  onSave,
}) => {
  const { t } = useI18n();
  const insets = useSafeAreaInsets();
  const effectivePlaceholder = placeholder ?? t('editor.placeholder');
  const effectiveTitle = title ?? t('editor.title');

  const [selection, setSelection] = useState({ start: value.length, end: value.length });
  const [pendingSelection, setPendingSelection] = useState<{ start: number; end: number } | undefined>(undefined);
  const [fullscreen, setFullscreen] = useState(false);
  const [userHighlightPref, setUserHighlightPref] = useState(true);
  const [historyState, setHistoryState] = useState<{ stack: string[]; idx: number }>({
    stack: [value],
    idx: 0,
  });
  const inputRef = useRef<TextInput>(null);
  const selectionClearTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);

  useEffect(() => {
    setHistoryState((prev) => {
      if (prev.stack[prev.idx] === value) return prev;
      return { stack: [value], idx: 0 };
    });
  }, [value]);

  useEffect(() => {
    return () => {
      if (selectionClearTimerRef.current) clearTimeout(selectionClearTimerRef.current);
    };
  }, []);

  const isLargeFile = value.length > HIGHLIGHT_CHAR_LIMIT;
  const { tokens, exceedsTokenLimit } = useMemo(() => {
    if (isLargeFile) return { tokens: [], exceedsTokenLimit: false };
    const parsed = tokenizeJavaScript(value);
    if (parsed.length > HIGHLIGHT_TOKEN_LIMIT) {
      return { tokens: [], exceedsTokenLimit: true };
    }
    return { tokens: parsed, exceedsTokenLimit: false };
  }, [value, isLargeFile]);

  const autoDisabledBySize = isLargeFile || exceedsTokenLimit;
  const highlightEnabled = userHighlightPref && !autoDisabledBySize;

  const { lineCount, maxLineChars } = useMemo(() => {
    let count = 1;
    let maxLen = 0;
    let curLen = 0;
    for (let i = 0; i < value.length; i++) {
      if (value.charCodeAt(i) === 10) {
        count++;
        if (curLen > maxLen) maxLen = curLen;
        curLen = 0;
      } else {
        curLen++;
      }
    }
    if (curLen > maxLen) maxLen = curLen;
    return { lineCount: count, maxLineChars: maxLen };
  }, [value]);

  const gutterWidth = Math.max(38, String(lineCount).length * 8 + 18);
  const canvasMinWidth = Math.max(260, Math.ceil(maxLineChars * 8.2) + 48);

  const pushHistory = (nextVal: string) => {
    const maxSnapshots = nextVal.length > 30000 ? 5 : 40;
    setHistoryState((prev) => {
      const sliced = prev.stack.slice(0, prev.idx + 1);
      if (sliced[sliced.length - 1] === nextVal) return prev;
      const updated = [...sliced, nextVal].slice(-maxSnapshots);
      return { stack: updated, idx: updated.length - 1 };
    });
  };

  const handleChange = (nextVal: string) => {
    pushHistory(nextVal);
    onChangeText(nextVal);
  };

  const handleUndo = () => {
    setHistoryState((prev) => {
      if (prev.idx <= 0) return prev;
      const nextIdx = prev.idx - 1;
      onChangeText(prev.stack[nextIdx]);
      return { ...prev, idx: nextIdx };
    });
  };

  const handleRedo = () => {
    setHistoryState((prev) => {
      if (prev.idx >= prev.stack.length - 1) return prev;
      const nextIdx = prev.idx + 1;
      onChangeText(prev.stack[nextIdx]);
      return { ...prev, idx: nextIdx };
    });
  };

  const insertSnippet = (insert: string, cursorOffset: number) => {
    const start = Math.min(selection.start, value.length);
    const end = Math.min(selection.end, value.length);
    const nextVal = value.slice(0, start) + insert + value.slice(end);
    const nextPos = start + cursorOffset;
    handleChange(nextVal);
    const nextSel = { start: nextPos, end: nextPos };
    setSelection(nextSel);
    setPendingSelection(nextSel);
    if (selectionClearTimerRef.current) clearTimeout(selectionClearTimerRef.current);
    selectionClearTimerRef.current = setTimeout(() => {
      setPendingSelection(undefined);
    }, 80);
    inputRef.current?.focus();
  };

  const canUndo = historyState.idx > 0;
  const canRedo = historyState.idx < historyState.stack.length - 1;

  const renderEditorBody = (isModal: boolean) => {
    const contentHeight = Math.max(
      isModal ? 420 : minHeight,
      lineCount * LINE_HEIGHT + 28,
    );

    return (
      <View style={[styles.container, isModal && styles.modalContainer]}>
        {/* Top status & action bar */}
        <View style={styles.headerBar}>
          <View style={styles.metaRow}>
            <Text style={styles.metaText} numberOfLines={1} ellipsizeMode="tail">
              {t('editor.statusLine', { lines: lineCount, kb: (value.length / 1024).toFixed(1) })}
              {!highlightEnabled ? t('editor.fastModeBadge') : ''}
            </Text>
          </View>
          <View style={styles.actionRow}>
            {!autoDisabledBySize && (
              <TouchableOpacity
                onPress={() => setUserHighlightPref((v) => !v)}
                style={[styles.iconBtn, userHighlightPref && styles.iconBtnActive]}>
                <Text style={styles.iconBtnText}>{userHighlightPref ? t('editor.highlightOn') : t('editor.highlightOff')}</Text>
              </TouchableOpacity>
            )}
            <TouchableOpacity
              onPress={handleUndo}
              disabled={!canUndo}
              style={[styles.iconBtn, !canUndo && styles.iconBtnDisabled]}>
              <Text style={styles.iconBtnText}>↶</Text>
            </TouchableOpacity>
            <TouchableOpacity
              onPress={handleRedo}
              disabled={!canRedo}
              style={[styles.iconBtn, !canRedo && styles.iconBtnDisabled]}>
              <Text style={styles.iconBtnText}>↷</Text>
            </TouchableOpacity>
            <TouchableOpacity
              onPress={() => setFullscreen(!isModal)}
              style={styles.iconBtn}>
              <Text style={styles.iconBtnText}>{isModal ? '✕' : '⛶'}</Text>
            </TouchableOpacity>
          </View>
        </View>

        {autoDisabledBySize && (
          <View style={styles.largeBanner}>
            <Text style={styles.largeBannerText}>
              {t('editor.largeFileBanner', { kb: (value.length / 1024).toFixed(1) })}
            </Text>
          </View>
        )}

        {/* Quick-insert symbol toolbar */}
        <ScrollView
          horizontal
          showsHorizontalScrollIndicator={false}
          keyboardShouldPersistTaps="always"
          style={styles.toolbar}
          contentContainerStyle={styles.toolbarContent}>
          {SNIPPETS.map((sn) => (
            <TouchableOpacity
              key={sn.label}
              onPress={() => insertSnippet(sn.insert, sn.cursorOffset)}
              style={styles.snippetChip}
              activeOpacity={0.7}>
              <Text style={styles.snippetText}>{sn.label}</Text>
            </TouchableOpacity>
          ))}
        </ScrollView>

        {/* Scrollable gutter + highlighted editor (or fast plain mode for large scripts) */}
        {highlightEnabled ? (
          <ScrollView
            style={[styles.scrollArea, { maxHeight: isModal ? undefined : minHeight + 80 }]}
            nestedScrollEnabled
            keyboardShouldPersistTaps="handled">
            <View style={[styles.editorRow, { minHeight: contentHeight }]}>
              {/* Line Numbers Gutter */}
              <View style={[styles.gutter, { width: gutterWidth }]}>
                {Array.from({ length: lineCount }, (_, idx) => (
                  <Text key={idx} style={styles.lineNumber} allowFontScaling={false}>
                    {idx + 1}
                  </Text>
                ))}
              </View>

              {/* Horizontally scrollable canvas so 1 logical line == 1 visual line */}
              <ScrollView
                horizontal
                nestedScrollEnabled
                showsHorizontalScrollIndicator={false}
                keyboardShouldPersistTaps="handled"
                style={{ flex: 1 }}
                contentContainerStyle={{ flexGrow: 1 }}>
                <View style={[styles.codeCanvas, { minWidth: canvasMinWidth }]}>
                  <View pointerEvents="none">
                    <Text style={styles.highlightLayer} allowFontScaling={false}>
                      {value.length === 0 ? (
                        <Text style={styles.placeholderText}>{effectivePlaceholder}</Text>
                      ) : (
                        tokens.map((tok, idx) => (
                          <Text key={idx} style={{ color: TOKEN_COLORS[tok.type] }}>
                            {tok.value}
                          </Text>
                        ))
                      )}
                      {'\n'}
                    </Text>
                  </View>

                  <TextInput
                    ref={inputRef}
                    style={[styles.textInput, { minHeight: contentHeight }]}
                    value={value}
                    selection={pendingSelection}
                    onChangeText={handleChange}
                    onSelectionChange={(e) => {
                      setSelection(e.nativeEvent.selection);
                      if (pendingSelection) setPendingSelection(undefined);
                    }}
                    multiline
                    scrollEnabled={false}
                    autoCapitalize="none"
                    autoCorrect={false}
                    spellCheck={false}
                    textAlignVertical="top"
                    underlineColorAndroid="transparent"
                    selectionColor="#D0BCFF"
                    cursorColor="#D0BCFF"
                    allowFontScaling={false}
                  />
                </View>
              </ScrollView>
            </View>
          </ScrollView>
        ) : (
          <TextInput
            ref={inputRef}
            style={[
              styles.fastPlainInput,
              { height: isModal ? undefined : minHeight + 60, flex: isModal ? 1 : undefined },
            ]}
            value={value}
            selection={pendingSelection}
            onChangeText={handleChange}
            onSelectionChange={(e) => {
              setSelection(e.nativeEvent.selection);
              if (pendingSelection) setPendingSelection(undefined);
            }}
            placeholder={effectivePlaceholder}
            placeholderTextColor="#6E6978"
            multiline
            scrollEnabled
            autoCapitalize="none"
            autoCorrect={false}
            spellCheck={false}
            textAlignVertical="top"
            selectionColor="#D0BCFF"
            cursorColor="#D0BCFF"
            allowFontScaling={false}
          />
        )}

        {isModal && onSave && (
          <View style={[styles.modalFooter, { paddingBottom: Math.max(12, insets.bottom + 8) }]}>
            <TouchableOpacity
              style={styles.saveModalBtn}
              onPress={() => {
                onSave();
                setFullscreen(false);
              }}>
              <Text style={styles.saveModalBtnText}>{t('editor.saveAndClose')}</Text>
            </TouchableOpacity>
          </View>
        )}
      </View>
    );
  };

  return (
    <>
      {!fullscreen && renderEditorBody(false)}
      <Modal
        visible={fullscreen}
        animationType="slide"
        statusBarTranslucent
        onRequestClose={() => setFullscreen(false)}>
        <View style={styles.modalRoot}>
          <StatusBar barStyle="light-content" />
          <KeyboardAvoidingView
            behavior={KEYBOARD_AVOIDING_BEHAVIOR}
            style={{ flex: 1 }}>
            <View style={[styles.modalTopBar, { paddingTop: Math.max(12, insets.top + 8) }]}>
              <Text style={styles.modalTitle} numberOfLines={1}>{effectiveTitle}</Text>
              <TouchableOpacity onPress={() => setFullscreen(false)} style={styles.closeBtn}>
                <Text style={styles.closeBtnText}>{t('common.close')}</Text>
              </TouchableOpacity>
            </View>
            {fullscreen && renderEditorBody(true)}
          </KeyboardAvoidingView>
        </View>
      </Modal>
    </>
  );
};

const styles = StyleSheet.create({
  container: {
    backgroundColor: '#141218',
    borderRadius: 14,
    borderWidth: 1,
    borderColor: '#49454F',
    overflow: 'hidden',
  },
  modalContainer: {
    flex: 1,
    borderRadius: 0,
    borderWidth: 0,
  },
  headerBar: {
    flexDirection: 'row',
    alignItems: 'center',
    justifyContent: 'space-between',
    paddingHorizontal: 12,
    paddingVertical: 8,
    backgroundColor: '#1D1B20',
    borderBottomWidth: 1,
    borderBottomColor: '#2B2930',
  },
  metaRow: {
    flex: 1,
    minWidth: 0,
    marginRight: 8,
    flexDirection: 'row',
    alignItems: 'center',
  },
  metaText: {
    color: '#938F99',
    fontSize: 11,
    fontFamily: MONO_FONT,
    flexShrink: 1,
  },
  actionRow: {
    flexDirection: 'row',
    flexShrink: 0,
    gap: 6,
  },
  iconBtn: {
    paddingHorizontal: 9,
    paddingVertical: 4,
    borderRadius: 6,
    backgroundColor: '#2B2930',
  },
  iconBtnActive: {
    backgroundColor: '#4F378B',
  },
  iconBtnDisabled: {
    opacity: 0.35,
  },
  iconBtnText: {
    color: '#E6E0E9',
    fontSize: 13,
    fontWeight: '600',
  },
  toolbar: {
    backgroundColor: '#1A181F',
    borderBottomWidth: 1,
    borderBottomColor: '#2B2930',
    flexGrow: 0,
    flexShrink: 0,
  },
  toolbarContent: {
    paddingHorizontal: 10,
    paddingVertical: 7,
    gap: 6,
    alignItems: 'center',
  },
  snippetChip: {
    paddingHorizontal: 10,
    paddingVertical: 5,
    borderRadius: 6,
    backgroundColor: '#2B2930',
    borderWidth: 1,
    borderColor: '#3B383E',
    justifyContent: 'center',
    alignItems: 'center',
  },
  snippetText: {
    color: '#D0BCFF',
    fontSize: 12,
    lineHeight: 16,
    fontFamily: MONO_FONT,
    fontWeight: '600',
    includeFontPadding: false,
  },
  scrollArea: {
    flexGrow: 1,
  },
  editorRow: {
    flexDirection: 'row',
  },
  gutter: {
    width: 38,
    paddingTop: 12,
    paddingBottom: 12,
    paddingRight: 8,
    backgroundColor: '#19171E',
    borderRightWidth: 1,
    borderRightColor: '#2B2930',
    alignItems: 'flex-end',
  },
  lineNumber: {
    color: '#6E6978',
    fontSize: 11,
    lineHeight: LINE_HEIGHT,
    fontFamily: MONO_FONT,
    includeFontPadding: false,
  },
  codeCanvas: {
    flex: 1,
    position: 'relative',
  },
  highlightLayer: {
    padding: 12,
    fontFamily: MONO_FONT,
    fontSize: FONT_SIZE,
    lineHeight: LINE_HEIGHT,
    includeFontPadding: false,
  },
  placeholderText: {
    color: '#6E6978',
  },
  textInput: {
    position: 'absolute',
    top: 0,
    left: 0,
    right: 0,
    bottom: 0,
    padding: 12,
    fontFamily: MONO_FONT,
    fontSize: FONT_SIZE,
    lineHeight: LINE_HEIGHT,
    // Android RN Fabric treats color:'transparent' (0x00000000) as unset -> #000000 black.
    // Non-zero alpha (1/255) forces Android to apply an invisible text color instead of black.
    color: 'rgba(20, 18, 24, 0.01)',
    backgroundColor: 'transparent',
    includeFontPadding: false,
  },
  largeBanner: {
    backgroundColor: '#2B241A',
    paddingHorizontal: 12,
    paddingVertical: 6,
    borderBottomWidth: 1,
    borderBottomColor: '#49454F',
  },
  largeBannerText: {
    color: '#FFD599',
    fontSize: 11,
    lineHeight: 16,
  },
  fastPlainInput: {
    padding: 12,
    fontFamily: MONO_FONT,
    fontSize: FONT_SIZE,
    lineHeight: LINE_HEIGHT,
    color: '#E6E0E9',
    backgroundColor: '#141218',
    includeFontPadding: false,
  },
  modalRoot: {
    flex: 1,
    backgroundColor: '#0F0D13',
  },
  modalTopBar: {
    flexDirection: 'row',
    justifyContent: 'space-between',
    alignItems: 'center',
    paddingHorizontal: 16,
    paddingVertical: 12,
    backgroundColor: '#1D1B20',
    borderBottomWidth: 1,
    borderBottomColor: '#49454F',
  },
  modalTitle: {
    color: '#E6E0E9',
    fontSize: 16,
    fontWeight: '700',
    flex: 1,
    marginRight: 12,
  },
  closeBtn: {
    paddingHorizontal: 12,
    paddingVertical: 6,
    borderRadius: 8,
    backgroundColor: '#2B2930',
  },
  closeBtnText: {
    color: '#D0BCFF',
    fontWeight: '600',
    fontSize: 13,
  },
  modalFooter: {
    padding: 12,
    backgroundColor: '#1D1B20',
    borderTopWidth: 1,
    borderTopColor: '#49454F',
  },
  saveModalBtn: {
    backgroundColor: '#D0BCFF',
    paddingVertical: 12,
    borderRadius: 10,
    alignItems: 'center',
  },
  saveModalBtnText: {
    color: '#381E72',
    fontWeight: '700',
    fontSize: 14,
  },
});
