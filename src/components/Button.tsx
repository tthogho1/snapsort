import { Pressable, StyleSheet, Text } from 'react-native';
import { colors, space } from './theme';

type Props = {
  title: string;
  onPress: () => void;
  disabled?: boolean;
  /** Secondary buttons are outlined. */
  variant?: 'primary' | 'secondary';
  testID?: string;
};

/** Pressable with a consistent look; exposes `disabled` for tests and accessibility. */
export function Button({ title, onPress, disabled = false, variant = 'primary', testID }: Props) {
  const primary = variant === 'primary';
  return (
    <Pressable
      testID={testID}
      accessibilityRole="button"
      accessibilityState={{ disabled }}
      disabled={disabled}
      onPress={onPress}
      style={({ pressed }) => [
        styles.base,
        primary ? styles.primary : styles.secondary,
        disabled && (primary ? styles.primaryDisabled : styles.secondaryDisabled),
        pressed && !disabled && styles.pressed,
      ]}>
      <Text
        style={[
          styles.label,
          primary ? styles.primaryLabel : styles.secondaryLabel,
          disabled && !primary && styles.disabledLabel,
        ]}>
        {title}
      </Text>
    </Pressable>
  );
}

const styles = StyleSheet.create({
  base: {
    borderRadius: 8,
    paddingVertical: space.m,
    paddingHorizontal: space.l,
    alignItems: 'center',
  },
  primary: { backgroundColor: colors.primary },
  primaryDisabled: { backgroundColor: colors.disabled },
  secondary: { borderWidth: 1, borderColor: colors.primary, backgroundColor: colors.surface },
  secondaryDisabled: { borderColor: colors.border },
  pressed: { opacity: 0.8 },
  label: { fontSize: 16, fontWeight: '600' },
  primaryLabel: { color: colors.primaryText },
  secondaryLabel: { color: colors.primary },
  disabledLabel: { color: colors.disabled },
});
