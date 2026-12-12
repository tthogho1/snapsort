/**
 * SCR-03 設定画面 (basic-design 2-3, detailed-design 7-2): target folder, S3 settings,
 * confidence threshold, connection test, save, model information.
 */
import { useEffect, useState } from 'react';
import { Linking, ScrollView, StyleSheet, Text, View } from 'react-native';
import { Button } from '../components/Button';
import { FieldInput } from '../components/FieldInput';
import { ThresholdSlider } from '../components/ThresholdSlider';
import { Toast } from '../components/Toast';
import { colors, space } from '../components/theme';
import { LICENSE_NAME, SOURCE_CODE_URL, THRESHOLD_DEFAULT } from '../constants';
import { useBatch } from '../hooks/useBatch';
import { useSettings } from '../hooks/useSettings';
import { useToast } from '../hooks/useToast';
import { MSG, fieldErrorMessage } from '../messages';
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
  const [errors, setErrors] = useState<Partial<Record<SettingsField, string>>>(
    {},
  );
  const [busy, setBusy] = useState<'save' | 'test' | 'pick' | null>(null);
  const { toast, notify, showError, hide: hideToast } = useToast();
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

  const onSave = async () => {
    setBusy('save');
    try {
      const result = await save({ ...form });
      const next: Partial<Record<SettingsField, string>> = {};
      for (const err of result.errors) {
        next[err.field as SettingsField] = fieldErrorMessage(err.code);
      }
      setErrors(next);
      if (result.ok) {
        setDirty(false);
        notify(MSG.MSG_030, 'info');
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
      notify(r.ok ? MSG.MSG_032 : MSG.MSG_033, r.ok ? 'info' : 'error');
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
        <Section title="対象フォルダ">
          <Text style={styles.folderName} testID="folder-name">
            {settings?.targetFolderName ?? '未設定'}
          </Text>
          <Button
            title={busy === 'pick' ? '選択しています…' : 'フォルダを選択'}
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

        <Section title="S3 の送信先">
          <FieldInput
            label="AWS リージョン"
            value={form.awsRegion}
            onChangeText={v => edit('awsRegion', v)}
            placeholder="ap-northeast-1"
            error={errors.awsRegion}
            testID="input-region"
          />
          <FieldInput
            label="バケット名"
            value={form.bucket}
            onChangeText={v => edit('bucket', v)}
            placeholder="snapsort-photos"
            error={errors.bucket}
            testID="input-bucket"
          />
          <FieldInput
            label="ベースフォルダ"
            value={form.basePrefix}
            onChangeText={v => edit('basePrefix', v)}
            placeholder="snapsort"
            error={errors.basePrefix}
            testID="input-prefix"
          />
          <FieldInput
            label="Cognito ID プール ID"
            value={form.identityPoolId}
            onChangeText={v => edit('identityPoolId', v)}
            placeholder="ap-northeast-1:xxxxxxxx-xxxx-xxxx-xxxx-xxxxxxxxxxxx"
            error={errors.identityPoolId}
            testID="input-pool"
          />
        </Section>

        <Section title="分類">
          <ThresholdSlider
            value={form.confidenceThreshold}
            onChange={v => edit('confidenceThreshold', v)}
            error={errors.confidenceThreshold}
          />
        </Section>

        <View style={styles.actions}>
          {isRunning ? (
            <Text style={styles.note} testID="save-blocked">
              {MSG.MSG_031}
            </Text>
          ) : null}
          <Button
            title={busy === 'save' ? '保存しています…' : '保存'}
            disabled={busy !== null || isRunning}
            onPress={onSave}
            testID="save-button"
          />
          <Button
            title={busy === 'test' ? '確認しています…' : '接続テスト'}
            variant="secondary"
            disabled={busy !== null || dirty || !savedS3}
            onPress={onTest}
            testID="test-button"
          />
          {dirty || !savedS3 ? (
            <Text style={styles.note}>
              接続テストは、保存した設定で行います
            </Text>
          ) : null}
        </View>

        <Section title="モデル情報">
          <Text style={styles.info} testID="model-info">
            {model
              ? `${model.name}@${model.version}（${model.numClasses} クラス）`
              : '—'}
          </Text>
          <Text style={styles.info}>ライセンス: {LICENSE_NAME}</Text>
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
});
