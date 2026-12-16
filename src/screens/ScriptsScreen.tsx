import React, { useContext } from 'react';
import { ScrollView, Text, TextInput, TouchableOpacity, View } from 'react-native';
import { CodeEditor } from '../components/CodeEditor';
import { Pill } from '../components/UiPrimitives';
import { useI18n } from '../i18n';
import { ThemeCtx } from '../theme/theme';
import {
  DynamicLibrary,
  LibraryAbi,
  LibraryLoadStage,
  SavedScript,
} from '../types/xhermes';

interface ScriptsScreenProps {
  newScriptName: string;
  onChangeNewScriptName: (v: string) => void;
  newScriptType: 'pre' | 'post';
  onChangeNewScriptType: (t: 'pre' | 'post') => void;
  newScriptCode: string;
  onChangeNewScriptCode: (v: string) => void;
  onAddNewScript: () => void;
  scripts: SavedScript[];
  selectedScriptId: string | null;
  selectedScript?: SavedScript;
  onSelectScript: (sc: SavedScript) => void;
  onUpdateScript: (id: string, code: string) => void;
  onDeleteScript: (id: string) => void;
  onShowToast: (msg: string) => void;
  dynamicLibraries: DynamicLibrary[];
  deviceAbi: string;
  newLibName: string;
  onChangeNewLibName: (v: string) => void;
  newLibExportHint: string;
  onChangeNewLibExportHint: (v: string) => void;
  newLibStage: LibraryLoadStage;
  onChangeNewLibStage: (stage: LibraryLoadStage) => void;
  newLibAbi: LibraryAbi;
  onChangeNewLibAbi: (abi: LibraryAbi) => void;
  onPickLibraryFile: () => void;
  onInspectLibrarySymbols: (lib: DynamicLibrary) => void;
  onDeleteLibrary: (id: string) => void;
}

export const ScriptsScreen: React.FC<ScriptsScreenProps> = ({
  newScriptName,
  onChangeNewScriptName,
  newScriptType,
  onChangeNewScriptType,
  newScriptCode,
  onChangeNewScriptCode,
  onAddNewScript,
  scripts,
  selectedScriptId,
  selectedScript,
  onSelectScript,
  onUpdateScript,
  onDeleteScript,
  onShowToast,
  dynamicLibraries,
  deviceAbi,
  newLibName,
  onChangeNewLibName,
  newLibExportHint,
  onChangeNewLibExportHint,
  newLibStage,
  onChangeNewLibStage,
  newLibAbi,
  onChangeNewLibAbi,
  onPickLibraryFile,
  onInspectLibrarySymbols,
  onDeleteLibrary,
}) => {
  const { C, s } = useContext(ThemeCtx);
  const { t } = useI18n();

  return (
    <ScrollView contentContainerStyle={s.scroll} keyboardShouldPersistTaps="handled" showsVerticalScrollIndicator={false}>
      {/* New script form */}
      <View style={s.card}>
        <Text style={s.cardTitle}>{t('scripts.newScript')}</Text>
        <TextInput
          style={s.input}
          placeholder={t('scripts.namePlaceholder')}
          placeholderTextColor={C.outline}
          value={newScriptName}
          onChangeText={onChangeNewScriptName}
        />
        <View style={s.typeRow}>
          <Text style={[s.miniLabel, { marginBottom: 0, marginRight: 8 }]}>{t('scripts.typeLabel')}</Text>
          <Pill label={t('scripts.typePre')} selected={newScriptType === 'pre'} onPress={() => onChangeNewScriptType('pre')} />
          <Pill label={t('scripts.typePost')} selected={newScriptType === 'post'} onPress={() => onChangeNewScriptType('post')} />
        </View>
        <CodeEditor
          value={newScriptCode}
          onChangeText={onChangeNewScriptCode}
          placeholder={t('scripts.codePlaceholder')}
          minHeight={180}
          title={newScriptName.trim() || t('scripts.newScriptDefault')}
        />
        <TouchableOpacity style={[s.btnPrimary, { marginTop: 12, alignSelf: 'stretch' }]} onPress={onAddNewScript}>
          <Text style={s.btnPrimaryText}>{t('scripts.saveToLibrary')}</Text>
        </TouchableOpacity>
      </View>

      {/* Script library */}
      <View style={s.card}>
        <Text style={s.cardTitle}>{t('scripts.savedScripts', { count: scripts.length })}</Text>
        <ScrollView horizontal showsHorizontalScrollIndicator={false} contentContainerStyle={{ paddingVertical: 4 }}>
          {scripts.map(sc => (
            <Pill
              key={sc.id}
              label={`${sc.name} (${sc.type === 'pre' ? 'Pre' : 'Post'})`}
              selected={selectedScriptId === sc.id}
              onPress={() => onSelectScript(sc)}
            />
          ))}
        </ScrollView>
      </View>

      {/* Edit selected script */}
      {selectedScript && (
        <View style={s.card}>
          <Text style={s.cardTitle}>{t('scripts.editTitle', { name: selectedScript.name })}</Text>
          <CodeEditor
            key={selectedScript.id}
            value={selectedScript.code}
            onChangeText={val => onUpdateScript(selectedScript.id, val)}
            placeholder={t('scripts.codePlaceholder')}
            minHeight={260}
            title={t('scripts.editTitle', { name: selectedScript.name })}
            onSave={() => onShowToast(t('scripts.scriptSaved'))}
          />
          <Text style={s.hintText}>{t('scripts.autoSaveHint')}</Text>
          {!selectedScript.id.startsWith('default-') && (
            <TouchableOpacity style={s.btnDanger} onPress={() => onDeleteScript(selectedScript.id)}>
              <Text style={s.btnDangerText}>{t('scripts.deletePermanent')}</Text>
            </TouchableOpacity>
          )}
        </View>
      )}

      {/* Dynamic Libraries (.so) Manager */}
      <View style={s.card}>
        <Text style={s.cardTitle}>{t('scripts.dynamicLibs', { count: dynamicLibraries.length })}</Text>
        <Text style={s.cardDesc}>{t('scripts.dynamicLibsDesc', { abi: deviceAbi })}</Text>
        <TextInput
          style={s.input}
          placeholder={t('scripts.libNamePlaceholder')}
          placeholderTextColor={C.outline}
          value={newLibName}
          onChangeText={onChangeNewLibName}
          autoCapitalize="none"
          autoCorrect={false}
        />
        <TextInput
          style={s.input}
          placeholder={t('scripts.libExportPlaceholder')}
          placeholderTextColor={C.outline}
          value={newLibExportHint}
          onChangeText={onChangeNewLibExportHint}
          autoCapitalize="none"
          autoCorrect={false}
        />

        <Text style={[s.miniLabel, { marginTop: 4, marginBottom: 6 }]}>{t('scripts.loadStage')}</Text>
        <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: 6 }}>
          <Pill label={t('scripts.stageEarly')} selected={newLibStage === 'early'} onPress={() => onChangeNewLibStage('early')} />
          <Pill label={t('scripts.stageBefore')} selected={newLibStage === 'before_bundle'} onPress={() => onChangeNewLibStage('before_bundle')} />
          <Pill label={t('scripts.stageAfter')} selected={newLibStage === 'after_bundle'} onPress={() => onChangeNewLibStage('after_bundle')} />
        </View>

        <Text style={[s.miniLabel, { marginTop: 10, marginBottom: 6 }]}>{t('scripts.targetAbi')}</Text>
        <View style={{ flexDirection: 'row', flexWrap: 'wrap', gap: 6 }}>
          <Pill label={t('scripts.abiAny')} selected={newLibAbi === 'any'} onPress={() => onChangeNewLibAbi('any')} />
          <Pill label="arm64-v8a" selected={newLibAbi === 'arm64-v8a'} onPress={() => onChangeNewLibAbi('arm64-v8a')} />
          <Pill label="armeabi-v7a" selected={newLibAbi === 'armeabi-v7a'} onPress={() => onChangeNewLibAbi('armeabi-v7a')} />
          <Pill label="x86_64" selected={newLibAbi === 'x86_64'} onPress={() => onChangeNewLibAbi('x86_64')} />
          <Pill label="x86" selected={newLibAbi === 'x86'} onPress={() => onChangeNewLibAbi('x86')} />
        </View>

        <TouchableOpacity
          style={[s.btnPrimary, { marginTop: 14, alignSelf: 'stretch' }]}
          onPress={onPickLibraryFile}
        >
          <Text style={s.btnPrimaryText}>{t('scripts.pickSo')}</Text>
        </TouchableOpacity>

        {dynamicLibraries.length > 0 && (
          <View style={{ marginTop: 14, gap: 10 }}>
            {dynamicLibraries.map(lib => (
              <View
                key={lib.id}
                style={{
                  padding: 12,
                  borderRadius: 12,
                  backgroundColor: C.surfaceHigh,
                  borderWidth: 1,
                  borderColor: C.outlineVar,
                }}
              >
                <Text style={{ color: C.onSurface, fontWeight: '700', fontSize: 14 }} numberOfLines={1}>
                  {lib.name}
                </Text>
                {lib.fileName && lib.fileName !== lib.name && (
                  <Text style={{ color: C.outline, fontSize: 11, marginTop: 1 }} numberOfLines={1}>
                    {t('scripts.fileLabel', { name: lib.fileName })}
                  </Text>
                )}
                <Text style={{ color: C.onSurfaceVar, fontSize: 11, marginTop: 4 }}>
                  {lib.loadStage} • ABI: {lib.abi}
                  {lib.sizeBytes ? ` • ${(lib.sizeBytes / 1024).toFixed(1)} KB` : ''}
                  {lib.hermesExportHint ? ` • Export: ${lib.hermesExportHint}` : ''}
                </Text>
                <View style={{ flexDirection: 'row', gap: 8, marginTop: 10 }}>
                  <TouchableOpacity
                    onPress={() => onInspectLibrarySymbols(lib)}
                    style={{
                      flex: 1,
                      paddingVertical: 8,
                      borderRadius: 8,
                      backgroundColor: C.primaryContainer,
                      alignItems: 'center',
                    }}
                  >
                    <Text style={{ color: C.onPrimaryContainer, fontSize: 12, fontWeight: '700' }}>
                      {t('scripts.showSymbols')}
                    </Text>
                  </TouchableOpacity>
                  <TouchableOpacity
                    onPress={() => onDeleteLibrary(lib.id)}
                    style={{
                      paddingHorizontal: 14,
                      paddingVertical: 8,
                      borderRadius: 8,
                      backgroundColor: C.errorContainer,
                      alignItems: 'center',
                    }}
                  >
                    <Text style={{ color: C.error, fontSize: 12, fontWeight: '700' }}>{t('common.delete')}</Text>
                  </TouchableOpacity>
                </View>
              </View>
            ))}
          </View>
        )}
      </View>
    </ScrollView>
  );
};
