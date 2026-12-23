/**
 * SCR-03 設定画面 (basic-design 2-3, detailed-design 7-2): target folder, S3 settings,
 * confidence threshold, connection test, save, model information.
 */
import { useEffect, useState } from 'react';
import { Linking, Pressable, ScrollView, StyleSheet, Text, View } from 'react-native';
import { Button } from '../components/Button';
import { FieldInput } from '../components/FieldInput';
import { ThresholdSlider } from '../components/ThresholdSlider';
import { Toast } from '../components/Toast';
import { colors, space } from '../components/theme';
import { LICENSE_NAME, SOURCE_CODE_URL, THRESHOLD_DEFAULT } from '../constants';
import { useBatch } from '../hooks/useBatch';
import { useSettings } from '../hooks/useSettings';
import { useToast } from '../hooks/useToast';
import { LANGUAGE_NAMES, LANGUAGE_SETTINGS, type LanguageSetting } from '../i18n';
import { useI18n } from '../i18n/useI18n';
import { fieldErrorMessage } from '../messages';
import { snapSort } from '../native/snapSort';
import type { ModelInfo, Settings, SettingsField } from '../types';

type Form = {
  awsRegion: string;
  bucket: string;
  basePrefix: string;
  identityPoolId: string;
  confidenceThreshold: number;
};

const toForm = (s: Settings | null): Form => ({
  awsRegion: s?.awsRegion ?? '',
  bucket: s?.bucket ?? '',
  basePrefix: s?.basePrefix ?? '',
  identityPoolId: s?.identityPoolId ?? '',
  confidenceThreshold: s?.confidenceThreshold ?? THRESHOLD_DEFAULT,
});

export function SettingsScreen() {
  const { settings, save, pickFolder, testConnection } = useSettings();
  const { isRunning } = useBatch();
  const [form, setForm] = useState<Form>(toForm(null));
  const [dirty, setDirty] = useState(false);
  // Validation codes, not text: the text is looked up in the language shown, so it follows a
  // language change (O-06).
  const [errorCodes, setErrors] = useState<Partial<Record<SettingsField, string>>>(
    {},
  );
  const [busy, setBusy] = useState<'save' | 'test' | 'pick' | null>(null);
  const { toast, notify, showError, hide: hideToast } = useToast();
  const { t, setting: language, deviceLanguage, setLanguage } = useI18n();
  const errors: Partial<Record<SettingsField, string>> = {};
  for (const [field, code] of Object.entries(errorCodes)) {
    if (code) {
      errors[field as SettingsField] = fieldErrorMessage(t, code);
    }
  }
  const [model, setModel] = useState<ModelInfo | null>(null);


  // Saved values fill the form unless the user has unsaved edits.
  useEffect(() => {
    if (settings && !dirty) {
      setForm(toForm(settings));
    }
  }, [settings, dirty]);

  useEffect(() => {
    snapSort.getModelInfo().then(setModel, () => setModel(null));
  }, []);

  const edit = <K extends keyof Form>(key: K, value: Form[K]) => {
    setForm(f => ({ ...f, [key]: value }));
    setDirty(true);
    setErrors(e => ({ ...e, [key]: undefined }));
  };

  const onPickFolder = async () => {
    setBusy('pick');
    try {
      const folder = await pickFolder();
      if (folder) {
        setErrors(e => ({ ...e, targetFolderUri: undefined }));
      }
    } catch (e) {
      showError(e);
    } finally {
      setBusy(null);
    }
  };

  // Applied at once, apart from the form's Save: it changes only how the app is shown (O-06).
  const onLanguage = async (next: LanguageSetting) => {
    if (next !== language && !(await setLanguage(next))) {
      notify(t.MSG_035, 'error');
    }
  };

  const onSave = async () => {
    setBusy('save');
    try {
      const result = await save({ ...form });
      const next: Partial<Record<SettingsField, string>> = {};
      for (const err of result.errors) {
        next[err.field as SettingsField] = err.code;
      }
      setErrors(next);
      if (result.ok) {
        setDirty(false);
        notify(t.MSG_030, 'info');
      }
    } catch (e) {
      showError(e);
    } finally {
      setBusy(null);
    }
  };

  const onTest = async () => {
    setBusy('test');
    try {
      const r = await testConnection();
      notify(r.ok ? t.MSG_032 : t.MSG_033, r.ok ? 'info' : 'error');
    } catch (e) {
      showError(e);
    } finally {
      setBusy(null);
    }
  };

  const savedS3 =
    settings?.awsRegion != null && settings.identityPoolId != null;

  return (
    <View style={styles.screen}>
      <ScrollView
        contentContainerStyle={styles.content}
        keyboardShouldPersistTaps="handled"
        testID="settings-screen"
      >
        <Section title={t.settings.folderSection}>
          <Text style={styles.folderName} testID="folder-name">
            {settings?.targetFolderName ?? t.common.notSet}
          </Text>
          <Button
            title={busy === 'pick' ? t.settings.picking : t.settings.pickFolder}
            variant="secondary"
            disabled={busy !== null || isRunning}
            onPress={onPickFolder}
            testID="pick-folder-button"
          />
          {errors.targetFolderUri ? (
            <Text style={styles.error} testID="folder-error">
              {errors.targetFolderUri}
            </Text>
          ) : null}
        </Section>

        <Section title={t.settings.s3Section}>
          <FieldInput
            label={t.settings.region}
            value={form.awsRegion}
            onChangeText={v => edit('awsRegion', v)}
            placeholder="ap-northeast-1"
            error={errors.awsRegion}
            testID="input-region"
          />
          <FieldInput
            label={t.settings.bucket}
            value={form.bucket}
            onChangeText={v => edit('bucket', v)}
            placeholder="snapsort-photos"
            error={errors.bucket}
            testID="input-bucket"
          />
          <FieldInput
            label={t.settings.prefix}
            value={form.basePrefix}
            onChangeText={v => edit('basePrefix', v)}
            placeholder="snapsort"
            error={errors.basePrefix}
            testID="input-prefix"
          />
          <FieldInput
            label={t.settings.pool}
            value={form.identityPoolId}
            onChangeText={v => edit('identityPoolId', v)}
            placeholder="ap-northeast-1:xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx"
            error={errors.identityPoolId}
            testID="input-pool"
          />
        </Section>

        <Section title={t.settings.classifySection}>
          <ThresholdSlider
            value={form.confidenceThreshold}
            onChange={v => edit('confidenceThreshold', v)}
            error={errors.confidenceThreshold}
          />
        </Section>

        <View style={styles.actions}>
          {isRunning ? (
            <Text style={styles.note} testID="save-blocked">
              {t.MSG_031}
            </Text>
          ) : null}
          <Button
            title={busy === 'save' ? t.common.saving : t.settings.save}
            disabled={busy !== null || isRunning}
            onPress={onSave}
            testID="save-button"
          />
          <Button
            title={busy === 'test' ? t.settings.testing : t.settings.test}
            variant="secondary"
            disabled={busy !== null || dirty || !savedS3}
            onPress={onTest}
            testID="test-button"
          />
          {dirty || !savedS3 ? (
            <Text style={styles.note}>
              {t.settings.testNote}
            </Text>
          ) : null}
        </View>

        <Section title={t.settings.languageSection}>
          <View style={styles.languages} accessibilityRole="radiogroup">
            {LANGUAGE_SETTINGS.map(option => (
              <Pressable
                key={option}
                style={[styles.language, option === language && styles.languageOn]}
                onPress={() => {
                  onLanguage(option); // never rejects; not returned, so a tap does not wait for the save
                }}
                accessibilityRole="radio"
                accessibilityState={{ checked: option === language }}
                testID={`language-${option}`}
              >
                <Text style={[styles.languageText, option === language && styles.languageTextOn]}>
                  {option === 'auto' ? t.settings.languageAuto(LANGUAGE_NAMES[deviceLanguage]) : LANGUAGE_NAMES[option]}
                </Text>
              </Pressable>
            ))}
          </View>
        </Section>

        <Section title={t.settings.modelSection}>
          <Text style={styles.info} testID="model-info">
            {model
              ? t.settings.model(model.name, model.version, model.numClasses)
              : '—'}
          </Text>
          <Text style={styles.info}>{t.settings.license(LICENSE_NAME)}</Text>
          <Text
            style={styles.link}
            accessibilityRole="link"
            onPress={() => Linking.openURL(SOURCE_CODE_URL)}
            testID="source-link"
          >
            {SOURCE_CODE_URL}
          </Text>
        </Section>
      </ScrollView>
      <Toast message={toast} onHide={hideToast} />
    </View>
  );
}

function Section({
  title,
  children,
}: {
  title: string;
  children: React.ReactNode;
}) {
  return (
    <View style={styles.section}>
      <Text style={styles.sectionTitle}>{title}</Text>
      {children}
    </View>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1, backgroundColor: colors.background },
  content: {
    padding: space.l,
    gap: space.l,
    backgroundColor: colors.background,
  },
  section: {
    backgroundColor: colors.surface,
    borderColor: colors.border,
    borderWidth: 1,
    borderRadius: 8,
    padding: space.l,
    gap: space.m,
  },
  sectionTitle: { fontSize: 16, fontWeight: '700', color: colors.text },
  folderName: { fontSize: 15, color: colors.text },
  error: { fontSize: 13, color: colors.error },
  actions: { gap: space.s },
  note: { fontSize: 13, color: colors.muted, textAlign: 'center' },
  info: { fontSize: 14, color: colors.text },
  link: {
    fontSize: 14,
    color: colors.primary,
    textDecorationLine: 'underline',
  },
  languages: { gap: space.s },
  language: {
    borderColor: colors.border,
    borderWidth: 1,
    borderRadius: 6,
    paddingVertical: space.m,
    paddingHorizontal: space.l,
  },
  languageOn: { borderColor: colors.primary, borderWidth: 2 },
  languageText: { fontSize: 15, color: colors.text },
  languageTextOn: { color: colors.primary, fontWeight: '700' },
});
