import { StyleSheet, Text, TextInput, View } from 'react-native';
import { colors, space } from './theme';

type Props = {
  label: string;
  value: string;
  onChangeText: (text: string) => void;
  placeholder?: string;
  /** Message shown under the field (MSG-040..047). */
  error?: string | null;
  editable?: boolean;
  testID: string;
};

/** Labelled single-line input for the settings screen. No auto-correct: values are identifiers. */
export function FieldInput({ label, value, onChangeText, placeholder, error, editable = true, testID }: Props) {
  return (
    <View style={styles.field}>
      <Text style={styles.label}>{label}</Text>
      <TextInput
        testID={testID}
        accessibilityLabel={label}
        style={[styles.input, error ? styles.inputError : null, !editable && styles.disabled]}
        value={value}
        onChangeText={onChangeText}
        placeholder={placeholder}
        placeholderTextColor={colors.disabled}
        autoCapitalize="none"
        autoCorrect={false}
        spellCheck={false}
        editable={editable}
      />
      {error ? (
        <Text style={styles.error} testID={`${testID}-error`}>
          {error}
        </Text>
      ) : null}
    </View>
  );
}

const styles = StyleSheet.create({
  field: { gap: space.xs },
  label: { fontSize: 14, fontWeight: '600', color: colors.text },
  input: {
    borderWidth: 1,
    borderColor: colors.border,
    borderRadius: 6,
    paddingHorizontal: space.m,
    paddingVertical: space.s,
    fontSize: 15,
    color: colors.text,
    backgroundColor: colors.surface,
  },
  inputError: { borderColor: colors.error },
  disabled: { backgroundColor: colors.background, color: colors.muted },
  error: { fontSize: 13, color: colors.error },
});
