import React, { useMemo, useRef, useState } from 'react';
import {
  Modal,
  Platform,
  SafeAreaView,
  ScrollView,
  StyleSheet,
  Text,
  TextInput,
  TouchableOpacity,
  View,
} from 'react-native';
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
  placeholder = '// JavaScript kodunuzu buraya yazın...',
  minHeight = 260,
  title = 'Kod Editörü',
  onSave,
}) => {
  const [selection, setSelection] = useState({ start: value.length, end: value.length });
  const { t } = useI18n();
  const [fullscreen, setFullscreen] = useState(false);
  const [userHighlightPref, setUserHighlightPref] = useState(true);
  const [history, setHistory] = useState<string[]>([value]);
  const [historyIdx, setHistoryIdx] = useState(0);
  const inputRef = useRef<TextInput>(null);

  const isLargeFile = value.length > HIGHLIGHT_CHAR_LIMIT;
  const tokens = useMemo(() => {
    if (isLargeFile || !userHighlightPref) return [];
    const parsed = tokenizeJavaScript(value);
    return parsed.length <= HIGHLIGHT_TOKEN_LIMIT ? parsed : [];
  }, [value, isLargeFile, userHighlightPref]);
  const highlightEnabled = userHighlightPref && !isLargeFile && (value.length === 0 || tokens.length > 0);
  const lineCount = useMemo(() => {
    let count = 1;
    for (let i = 0; i < value.length; i++) {
      if (value.charCodeAt(i) === 10) count++;
    }
    return count;
  }, [value]);

  const pushHistory = (nextVal: string) => {
    const maxSnapshots = nextVal.length > 30000 ? 5 : 40;
    setHistory((prev) => {
      const sliced = prev.slice(0, historyIdx + 1);
      if (sliced[sliced.length - 1] === nextVal) return sliced;
      const updated = [...sliced, nextVal].slice(-maxSnapshots);
      setHistoryIdx(updated.length - 1);
      return updated;
    });
  };

  const handleChange = (nextVal: string) => {
    pushHistory(nextVal);
    onChangeText(nextVal);
  };

  const handleUndo = () => {
    if (historyIdx <= 0) return;
    const nextIdx = historyIdx - 1;
    setHistoryIdx(nextIdx);
    onChangeText(history[nextIdx]);
  };

  const handleRedo = () => {
    if (historyIdx >= history.length - 1) return;
    const nextIdx = historyIdx + 1;
    setHistoryIdx(nextIdx);
    onChangeText(history[nextIdx]);
  };

  const insertSnippet = (insert: string, cursorOffset: number) => {
    const start = Math.min(selection.start, value.length);
    const end = Math.min(selection.end, value.length);
    const nextVal = value.slice(0, start) + insert + value.slice(end);
    const nextPos = start + cursorOffset;
    handleChange(nextVal);
    setSelection({ start: nextPos, end: nextPos });
    inputRef.current?.focus();
  };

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
            <Text style={styles.metaText}>
              {t('editor.statusLine', { lines: lineCount, kb: (value.length / 1024).toFixed(1) })}
              {!highlightEnabled ? t('editor.fastModeBadge') : ''}
            </Text>
          </View>
          <View style={styles.actionRow}>
            {!isLargeFile && (
              <TouchableOpacity
                onPress={() => setUserHighlightPref((v) => !v)}
                style={[styles.iconBtn, userHighlightPref && styles.iconBtnActive]}>
                <Text style={styles.iconBtnText}>{userHighlightPref ? t('editor.highlightOn') : t('editor.highlightOff')}</Text>
              </TouchableOpacity>
            )}
            <TouchableOpacity
              onPress={handleUndo}
              disabled={historyIdx <= 0}
              style={[styles.iconBtn, historyIdx <= 0 && styles.iconBtnDisabled]}>
              <Text style={styles.iconBtnText}>↶</Text>
            </TouchableOpacity>
            <TouchableOpacity
              onPress={handleRedo}
              disabled={historyIdx >= history.length - 1}
              style={[styles.iconBtn, historyIdx >= history.length - 1 && styles.iconBtnDisabled]}>
              <Text style={styles.iconBtnText}>↷</Text>
            </TouchableOpacity>
            <TouchableOpacity
              onPress={() => setFullscreen(!isModal)}
              style={styles.iconBtn}>
              <Text style={styles.iconBtnText}>{isModal ? '✕' : '⛶'}</Text>
            </TouchableOpacity>
          </View>
        </View>

        {!highlightEnabled && (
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
              <View style={styles.gutter}>
                {Array.from({ length: lineCount }, (_, idx) => (
                  <Text key={idx} style={styles.lineNumber}>
                    {idx + 1}
                  </Text>
                ))}
              </View>

              {/* Syntax Highlight Layer + Transparent TextInput */}
              <View style={styles.codeCanvas}>
                <Text
                  style={styles.highlightLayer}
                  pointerEvents="none"
                  allowFontScaling={false}>
                  {value.length === 0 ? (
                    <Text style={styles.placeholderText}>{placeholder}</Text>
                  ) : (
                    tokens.map((tok, idx) => (
                      <Text key={idx} style={{ color: TOKEN_COLORS[tok.type] }}>
                        {tok.value}
                      </Text>
                    ))
                  )}
                  {'\n'}
                </Text>

                <TextInput
                  ref={inputRef}
                  style={[styles.textInput, { minHeight: contentHeight }]}
                  value={value}
                  onChangeText={handleChange}
                  onSelectionChange={(e) => setSelection(e.nativeEvent.selection)}
                  multiline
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
            onChangeText={handleChange}
            onSelectionChange={(e) => setSelection(e.nativeEvent.selection)}
            placeholder={placeholder}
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
          <View style={styles.modalFooter}>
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
      {renderEditorBody(false)}
      <Modal
        visible={fullscreen}
        animationType="slide"
        onRequestClose={() => setFullscreen(false)}>
        <SafeAreaView style={styles.modalRoot}>
          <View style={styles.modalTopBar}>
            <Text style={styles.modalTitle} numberOfLines={1}>{title}</Text>
            <TouchableOpacity onPress={() => setFullscreen(false)} style={styles.closeBtn}>
              <Text style={styles.closeBtnText}>{t('common.close')}</Text>
            </TouchableOpacity>
          </View>
          {renderEditorBody(true)}
        </SafeAreaView>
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
    flexDirection: 'row',
    alignItems: 'center',
  },
  metaText: {
    color: '#938F99',
    fontSize: 11,
    fontFamily: MONO_FONT,
  },
  actionRow: {
    flexDirection: 'row',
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
    maxHeight: 40,
  },
  toolbarContent: {
    paddingHorizontal: 8,
    paddingVertical: 6,
    gap: 6,
    alignItems: 'center',
  },
  snippetChip: {
    paddingHorizontal: 10,
    paddingVertical: 4,
    borderRadius: 6,
    backgroundColor: '#2B2930',
    borderWidth: 1,
    borderColor: '#3B383E',
  },
  snippetText: {
    color: '#D0BCFF',
    fontSize: 12,
    fontFamily: MONO_FONT,
    fontWeight: '600',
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
