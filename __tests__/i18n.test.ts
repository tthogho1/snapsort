/** i18n (language helpers and message tables). Spec: docs/tests/unit/i18n.md (UT-I18N-001..015) */
import {
  LANGUAGE_NAMES,
  LANGUAGE_SETTINGS,
  MESSAGES,
  en,
  ja,
  resolveLanguage,
  runtimeLanguage,
  toLanguage,
  toSetting,
  type Language,
  type LanguageSetting,
} from '../src/i18n';

const JAPANESE = /[\u3000-\u303F\u3040-\u309F\u30A0-\u30FF\u4E00-\u9FFF\uFF00-\uFFEF]/;

type Table = Record<string, unknown>;

/** Every leaf path (string or function) of a table, e.g. `settings.languageAuto`. */
function leafPaths(table: Table, prefix = ''): string[] {
  return Object.entries(table).flatMap(([key, value]) => {
    const path = prefix ? `${prefix}.${key}` : key;
    return value !== null && typeof value === 'object' ? leafPaths(value as Table, path) : [path];
  });
}

const get = (table: Table, path: string): unknown =>
  path.split('.').reduce<unknown>((node, key) => (node as Table)[key], table);

/** Sample arguments for every formatter (ASCII only). */
const SAMPLE_ARGS: Record<string, unknown[]> = {
  progress: [3, 10],
  completed: [3, 10, 1],
  cancelled: [3, 10],
  savedPhoto: ['SNAP_1.jpg'],
  autoSavedPhoto: ['cat', 'SNAP_1.jpg'],
  'lastRun.heading': ['12/05 10:15'],
  'camera.targets': ['cat'],
  'labelPicker.selected': [3],
  'settings.languageAuto': ['English'],
  'settings.model': ['yolo26n-coco', '1', 3],
  'settings.license': ['Apache-2.0'],
};

/** Every string leaf and every formatter result of a table, by path. */
function renderedTexts(table: Table): [string, string][] {
  return leafPaths(table).map(path => {
    const value = get(table, path);
    if (typeof value === 'function') {
      const args = SAMPLE_ARGS[path];
      expect(args).toBeDefined();
      return [path, (value as (...a: unknown[]) => string)(...args)];
    }
    return [path, value as string];
  });
}

describe('toLanguage', () => {
  it.each([['ja'], ['ja-JP'], ['ja-Jpan-JP']])("UT-I18N-001 %j は 'ja'", input => {
    expect(toLanguage(input)).toBe('ja');
  });

  it.each([['en'], ['en-US'], ['fr-FR'], ['zh-CN'], ['jav'], ['jaX'], ['JA'], ['ja_JP'], ['']])(
    "UT-I18N-002 %j は 'en'",
    input => {
      expect(toLanguage(input)).toBe('en');
    },
  );

  it.each([[null], [undefined]])("UT-I18N-003 %p は例外なく 'en'", input => {
    expect(() => toLanguage(input)).not.toThrow();
    expect(toLanguage(input)).toBe('en');
  });
});

describe('toSetting', () => {
  it.each([
    ['auto', 'auto'],
    ['ja', 'ja'],
    ['en', 'en'],
    ['fr', 'auto'],
    ['JA', 'auto'],
    ['ja-JP', 'auto'],
    ['', 'auto'],
    [null, 'auto'],
    [undefined, 'auto'],
  ])('UT-I18N-004 toSetting(%p) → %s', (input, expected) => {
    expect(() => toSetting(input)).not.toThrow();
    expect(toSetting(input)).toBe(expected);
  });
});

describe('resolveLanguage', () => {
  it.each([
    ['auto', 'ja', 'ja'],
    ['auto', 'en', 'en'],
    ['ja', 'ja', 'ja'],
    ['ja', 'en', 'ja'],
    ['en', 'ja', 'en'],
    ['en', 'en', 'en'],
  ] as [LanguageSetting, Language, Language][])('UT-I18N-005 (%s, %s) → %s', (setting, device, expected) => {
    const result = resolveLanguage(setting, device);
    expect(result).toBe(expected);
    expect(result).not.toBe('auto');
  });
});

describe('runtimeLanguage', () => {
  afterEach(() => {
    jest.restoreAllMocks();
  });

  const stubLocale = (locale: unknown) =>
    jest.spyOn(Intl, 'DateTimeFormat').mockImplementation((() => ({ resolvedOptions: () => ({ locale }) })) as never);

  it.each([
    ['ja-JP', 'ja'],
    ['en-US', 'en'],
    ['de-DE', 'en'],
  ])('UT-I18N-006 ランタイムのロケール %s → %s', (locale, expected) => {
    stubLocale(locale);
    expect(runtimeLanguage()).toBe(expected);
  });

  it('UT-I18N-007 A: Intl.DateTimeFormat が例外を投げても en', () => {
    jest.spyOn(Intl, 'DateTimeFormat').mockImplementation((() => {
      throw new Error('no Intl');
    }) as never);
    expect(() => runtimeLanguage()).not.toThrow();
    expect(runtimeLanguage()).toBe('en');
  });

  it('UT-I18N-007 B: resolvedOptions が例外を投げても en', () => {
    jest.spyOn(Intl, 'DateTimeFormat').mockImplementation((() => ({
      resolvedOptions: () => {
        throw new Error('no options');
      },
    })) as never);
    expect(() => runtimeLanguage()).not.toThrow();
    expect(runtimeLanguage()).toBe('en');
  });

  it('UT-I18N-007 C: locale が undefined なら en', () => {
    stubLocale(undefined);
    expect(runtimeLanguage()).toBe('en');
  });
});

describe('constants', () => {
  it('UT-I18N-008 LANGUAGE_NAMES / LANGUAGE_SETTINGS / MESSAGES が決まった内容', () => {
    expect(LANGUAGE_NAMES).toEqual({ ja: '日本語', en: 'English' });
    expect([...LANGUAGE_SETTINGS]).toEqual(['auto', 'ja', 'en']);
    expect(MESSAGES.ja).toBe(ja);
    expect(MESSAGES.en).toBe(en);
    expect(Object.keys(MESSAGES).sort()).toEqual(['en', 'ja']);
  });
});

describe('table parity', () => {
  const GROUPS = ['common', 'tabs', 'home', 'progressPanel', 'lastRun', 'camera', 'labelPicker', 'settings'];
  const FORMATTER_LENGTHS: Record<string, number> = {
    progress: 2,
    completed: 3,
    cancelled: 2,
    savedPhoto: 1,
    autoSavedPhoto: 2,
    'lastRun.heading': 1,
    'camera.targets': 1,
    'labelPicker.selected': 1,
    'settings.languageAuto': 1,
    'settings.model': 3,
    'settings.license': 1,
  };

  it('UT-I18N-009 en と ja の葉のキー集合が（入れ子を含めて）一致する', () => {
    const enPaths = leafPaths(en as Table).sort();
    const jaPaths = leafPaths(ja as Table).sort();
    const onlyEn = enPaths.filter(p => !jaPaths.includes(p));
    const onlyJa = jaPaths.filter(p => !enPaths.includes(p));
    expect({ onlyEn, onlyJa }).toEqual({ onlyEn: [], onlyJa: [] });
    expect(enPaths).toEqual(jaPaths);
    for (const group of GROUPS) {
      expect(typeof (en as Table)[group]).toBe('object');
      expect(typeof (ja as Table)[group]).toBe('object');
    }
    for (const path of ['MSG_035', 'settings.languageSection', 'settings.languageAuto']) {
      expect(enPaths).toContain(path);
      expect(jaPaths).toContain(path);
    }
  });

  it('UT-I18N-010 各葉の型が en と ja で同じで、整形関数の引数の数も同じ', () => {
    for (const path of leafPaths(en as Table)) {
      expect({ path, type: typeof get(en as Table, path) }).toEqual({ path, type: typeof get(ja as Table, path) });
    }
    for (const [path, length] of Object.entries(FORMATTER_LENGTHS)) {
      expect({ path, length: (get(en as Table, path) as Function).length }).toEqual({ path, length });
      expect({ path, length: (get(ja as Table, path) as Function).length }).toEqual({ path, length });
    }
    const functionPaths = leafPaths(en as Table).filter(p => typeof get(en as Table, p) === 'function');
    expect(functionPaths.sort()).toEqual(Object.keys(FORMATTER_LENGTHS).sort());
  });

  it.each([
    ['en', en],
    ['ja', ja],
  ])('UT-I18N-011 %s の文字列と整形関数の結果が空でない', (_name, table) => {
    const texts = renderedTexts(table as Table);
    expect(texts.length).toBeGreaterThan(0);
    for (const [path, text] of texts) {
      expect({ path, ok: typeof text === 'string' && text.trim() !== '' }).toEqual({ path, ok: true });
    }
  });
});

describe('no Japanese in en', () => {
  it('UT-I18N-012 en の文字列と整形関数の結果に日本語の文字がない', () => {
    for (const [path, text] of renderedTexts(en as Table)) {
      expect({ path, japanese: JAPANESE.test(text) }).toEqual({ path, japanese: false });
    }
  });

  it('UT-I18N-012 同じ正規表現が ja の文では一致する（正規表現自体の確認）', () => {
    expect(JAPANESE.test(ja.MSG_001)).toBe(true);
    expect(JAPANESE.test(ja.progress(3, 10))).toBe(true);
    expect(JAPANESE.test(ja.home.start)).toBe(true);
  });
});

describe('en formatters', () => {
  it('UT-I18N-013 progress / completed / cancelled / savedPhoto / autoSavedPhoto の英語文言', () => {
    expect(en.progress(3, 10)).toBe('Classifying photos (3 / 10)');
    expect(en.progress(0, 0)).toBe('Classifying photos (0 / 0)');
    expect(en.completed(9, 1, 1)).toBe('Done. Sent 9 (1 unknown), failed 1');
    expect(en.completed(0, 0, 0)).toBe('Done. Sent 0 (0 unknown), failed 0');
    expect(en.cancelled(3, 1)).toBe('Stopped. Sent 3, failed 1');
    expect(en.savedPhoto('SNAP_20261221_101530.jpg')).toBe(
      'Saved (classified and sent next time): SNAP_20261221_101530.jpg',
    );
    expect(en.autoSavedPhoto('cat', 'SNAP_20261221_101530.jpg')).toBe('Auto-captured (cat): SNAP_20261221_101530.jpg');
    // The argument order is the same as in Japanese: sent 9, unknown 1, failed 1.
    expect(ja.completed(9, 1, 1)).toBe('完了しました。送信 9 件（うち unknown 1 件）、失敗 1 件');
  });

  it('UT-I18N-014 値を取るラベルが値を埋める', () => {
    expect(en.lastRun.heading('12/05 10:15')).toBe('Last run (started 12/05 10:15)');
    expect(en.camera.targets('cat, dog')).toBe('Targets: cat, dog');
    expect(en.labelPicker.selected(0)).toBe('0 selected');
    expect(en.labelPicker.selected(1)).toBe('1 selected');
    expect(en.labelPicker.selected(80)).toBe('80 selected');
    expect(en.settings.languageAuto('English')).toBe('Auto (device: English)');
    expect(en.settings.languageAuto('日本語')).toBe('Auto (device: 日本語)');
    expect(en.settings.model('yolo26n-coco', '1', 80)).toBe('yolo26n-coco@1 (80 classes)');
    expect(en.settings.license('Apache-2.0')).toBe('License: Apache-2.0');
  });
});

describe('en fixed messages (design 5-3)', () => {
  const DESIGN: [string, string][] = [
    ['MSG_001', 'Set the target folder and the S3 settings'],
    ['MSG_002', 'To take photos, choose a save folder in Settings'],
    ['MSG_005', 'There were no unprocessed photos'],
    ['MSG_007', 'Photos that failed will be sent again next time'],
    ['MSG_010', 'Could not run because some settings are missing'],
    ['MSG_011', 'Cannot access the target folder. Choose the folder again in Settings'],
    ['MSG_012', 'Could not load the classification model. Please reinstall the app'],
    ['MSG_021', 'Could not take the photo. Please try again'],
    ['MSG_022', 'The camera is not available. Allow camera access in Settings'],
    ['MSG_024', 'Auto-capture: waiting for a target'],
    ['MSG_025', 'Auto-capture: photo taken. The next one is taken after the target leaves the view'],
    ['MSG_026', 'Auto-capture: getting ready…'],
    ['MSG_027', 'Choose what to auto-capture'],
    ['MSG_028', 'Could not save the auto-capture settings'],
    ['MSG_029', 'Auto-capture: saving…'],
    ['MSG_030', 'Settings saved'],
    ['MSG_031', 'Settings cannot be changed while photos are being processed'],
    ['MSG_032', 'Connected'],
    ['MSG_033', 'Could not connect. Check the region and the identity pool ID'],
    ['MSG_034', 'Could not select the folder'],
    ['MSG_035', 'Could not save the language'],
    ['MSG_040', 'Required'],
    ['MSG_041', 'Invalid region (e.g. ap-northeast-1)'],
    ['MSG_042', 'Invalid bucket name'],
    ['MSG_043', 'Contains characters that are not allowed. Leave out the leading and trailing "/"'],
    ['MSG_044', 'Invalid identity pool ID'],
    ['MSG_045', 'The identity pool region does not match the AWS region'],
    ['MSG_046', 'Enter a value from 0.10 to 0.95'],
    ['MSG_047', 'Choose a target folder'],
    ['MSG_099', 'An unexpected error occurred'],
  ];

  it.each(DESIGN)('UT-I18N-015 en.%s が設計書 5-3 の文言と一致する', (key, text) => {
    expect((en as Table)[key]).toBe(text);
  });

  it('UT-I18N-015 メッセージ ID のキー集合が en と ja で同じ（30 件、MSG-035 を含む）', () => {
    const ids = (table: Table) => Object.keys(table).filter(k => /^MSG_\d+$/.test(k)).sort();
    expect(DESIGN).toHaveLength(30);
    expect(ids(en as Table)).toEqual(DESIGN.map(([k]) => k).sort());
    expect(ids(ja as Table)).toEqual(ids(en as Table));
  });
});
