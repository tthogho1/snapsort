/**
 * Chooses auto-capture targets (O-05): a full-screen list of the model's labels with a filter.
 * Choices are kept in the picker until 「決定」, so closing it any other way changes nothing.
 */
import { useEffect, useMemo, useRef, useState } from 'react';
import { FlatList, Modal, Pressable, StyleSheet, Text, TextInput, View } from 'react-native';
import { useSafeAreaInsets } from 'react-native-safe-area-context';
import { useI18n } from '../i18n/useI18n';
import { Button } from './Button';
import { colors, space } from './theme';

type Props = {
  visible: boolean;
  /** The model's labels, in class-id order. */
  labels: string[];
  selected: string[];
  onDone: (labels: string[]) => void;
  onCancel: () => void;
};

export function LabelPicker({ visible, labels, selected, onDone, onCancel }: Props) {
  const [chosen, setChosen] = useState<Set<string>>(() => new Set(selected));
  const [filter, setFilter] = useState('');
  // The modal is drawn edge to edge: keep the title and buttons clear of the system bars.
  const insets = useSafeAreaInsets();
  const { t } = useI18n();

  // Each opening starts from what is saved. Only on opening: a saved value arriving while the
  // picker is open (a new array) must not throw away the user's ticks.
  const wasVisible = useRef(false);
  useEffect(() => {
    if (visible && !wasVisible.current) {
      setChosen(new Set(selected));
      setFilter('');
    }
    wasVisible.current = visible;
  }, [visible, selected]);

  const shown = useMemo(() => {
    const f = filter.trim().toLowerCase();
    return f ? labels.filter(l => l.toLowerCase().includes(f)) : labels;
  }, [labels, filter]);

  const toggle = (label: string) =>
    setChosen(prev => {
      const next = new Set(prev);
      if (!next.delete(label)) {
        next.add(label);
      }
      return next;
    });

  return (
    <Modal visible={visible} animationType="slide" onRequestClose={onCancel} testID="label-picker">
      <View style={[styles.screen, { paddingTop: insets.top + space.l, paddingBottom: insets.bottom + space.l }]}>
        <Text style={styles.title}>{t.labelPicker.title}</Text>
        <TextInput
          style={styles.filter}
          value={filter}
          onChangeText={setFilter}
          placeholder={t.labelPicker.filter}
          autoCapitalize="none"
          autoCorrect={false}
          // Labels are English words: always open a plain Latin keyboard, even when the
          // app language is Japanese (Gboard would otherwise compose kana).
          keyboardType="visible-password"
          testID="label-filter"
        />
        <FlatList
          data={shown}
          keyExtractor={l => l}
          keyboardShouldPersistTaps="handled"
          renderItem={({ item }) => {
            const on = chosen.has(item);
            return (
              <Pressable
                style={styles.row}
                onPress={() => toggle(item)}
                accessibilityRole="checkbox"
                accessibilityState={{ checked: on }}
                testID={`label-option-${item}`}>
                <Text style={[styles.box, on && styles.boxOn]}>{on ? '✓' : ''}</Text>
                <Text style={styles.label}>{item}</Text>
              </Pressable>
            );
          }}
        />
        <View style={styles.actions}>
          <Text style={styles.count} testID="label-count">
            {t.labelPicker.selected(chosen.size)}
          </Text>
          <Button title={t.labelPicker.cancel} variant="secondary" onPress={onCancel} testID="label-cancel" />
          <Button
            // Saved in the model's order, so the chips read the same way every time.
            title={t.labelPicker.done}
            onPress={() => onDone(labels.filter(l => chosen.has(l)))}
            testID="label-done"
          />
        </View>
      </View>
    </Modal>
  );
}

const styles = StyleSheet.create({
  screen: { flex: 1, backgroundColor: colors.background, padding: space.l, gap: space.s },
  title: { fontSize: 18, fontWeight: '600', color: colors.text },
  filter: {
    borderWidth: 1,
    borderColor: colors.border,
    borderRadius: 6,
    backgroundColor: colors.surface,
    paddingHorizontal: space.m,
    paddingVertical: space.s,
    color: colors.text,
  },
  row: {
    flexDirection: 'row',
    alignItems: 'center',
    gap: space.m,
    paddingVertical: space.m,
    borderBottomWidth: StyleSheet.hairlineWidth,
    borderBottomColor: colors.border,
  },
  box: {
    width: 22,
    height: 22,
    borderWidth: 1,
    borderColor: colors.border,
    borderRadius: 4,
    textAlign: 'center',
    color: colors.primaryText,
  },
  boxOn: { backgroundColor: colors.primary, borderColor: colors.primary },
  label: { fontSize: 16, color: colors.text },
  actions: { flexDirection: 'row', alignItems: 'center', gap: space.s, justifyContent: 'flex-end' },
  count: { flex: 1, color: colors.muted },
});
