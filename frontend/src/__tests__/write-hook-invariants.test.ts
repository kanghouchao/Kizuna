import { readdirSync, readFileSync, statSync } from 'fs';
import { join, relative, sep } from 'path';
import ts from 'typescript';

/**
 * 利用者が起こす書き込みは共有の hook（useWrite / useVersionedWrite / useOperation）を通す。手書きの書き込みは
 * 「成功の案内を自分で出す」「送信中を isSubmitting で見る」のどちらかの形を取るので、その二つを名前の出現で見張る。
 * hook を使うファイルに混ざった手書き、注釈に hook の名前があるだけのファイル、案内も送信中の表示も持たない
 * 書き込みは見えない。反映の中の遷移は構文木で見張る（navigatesInReflection）。
 */
const SRC = join(__dirname, '..');
const LAYERS = ['_pages', 'widgets', 'features'];

/** useDeleteAction は useVersionedWrite の上に、use〜Operation は useOperation の上に建つ画面ごとの包み。 */
const WRITE_HOOK = /\buse(Write|VersionedWrite|DeleteAction|\w*Operation)\b/;

/** 呼び出しに限らない。関数として渡す形（.then(notify.success) など）も拾う。 */
const SUCCESS_NOTICE = /\bnotify\.success\b/;

/** 書き込みの hook を通さずに成功の案内を出してよいファイルと、その理由。 */
const SUCCESS_WITHOUT_HOOK: Record<string, string> = {
  'features/cast-invitation/ui/InvitationModal.tsx': 'クリップボードへの複写で、サーバへ書かない',
  '_pages/admin-staff/ui/TemporaryPasswordModal.tsx': 'クリップボードへの複写で、サーバへ書かない',
  '_pages/store-applicants/ui/ApplicantAttachmentsPanel.tsx':
    '行キーの操作（ADR 0037）。結果不明の照会・転送の中止・再送の鍵を自分で持つ',
};

const IS_SUBMITTING = /\bisSubmitting\b/;

/** isSubmitting を読んでよいファイルと、その理由。 */
const READS_IS_SUBMITTING: Record<string, string> = {
  '_pages/store-applicants/ui/ApplicantAttachmentsPanel.tsx':
    '行キーの操作（ADR 0037）。isSubmitting が結果不明の照会を始める時機も決める',
};

function mainFiles(dir: string): string[] {
  return readdirSync(dir).flatMap(entry => {
    const full = join(dir, entry);
    if (statSync(full).isDirectory()) return entry === '__tests__' ? [] : mainFiles(full);
    return /\.tsx?$/.test(entry) && !/\.test\.tsx?$/.test(entry) ? [full] : [];
  });
}

const sources = new Map(
  LAYERS.flatMap(layer => mainFiles(join(SRC, layer))).map(file => [
    relative(SRC, file).split(sep).join('/'),
    readFileSync(file, 'utf8'),
  ])
);

const REFLECTIONS = new Set(['onSuccess', 'onFailure']);

/**
 * 反映が遷移すると、応答を待つ間に利用者が始めた遷移を後から上書きする。onSuccess / onFailure という名の
 * プロパティの中に書かれた router.push / router.replace を構文木で探す。反映が呼ぶ別の関数の中の遷移は見えない。
 */
function navigatesInReflection(file: string, source: string): boolean {
  const reflections: ts.Node[] = [];
  const visit = (node: ts.Node) => {
    if (
      (ts.isPropertyAssignment(node) ||
        ts.isMethodDeclaration(node) ||
        ts.isShorthandPropertyAssignment(node)) &&
      ts.isIdentifier(node.name) &&
      REFLECTIONS.has(node.name.text) &&
      ts.isObjectLiteralExpression(node.parent)
    )
      reflections.push(node);
    ts.forEachChild(node, visit);
  };
  visit(ts.createSourceFile(file, source, ts.ScriptTarget.Latest, true));
  const navigates = (node: ts.Node): boolean =>
    (ts.isCallExpression(node) &&
      ts.isPropertyAccessExpression(node.expression) &&
      ts.isIdentifier(node.expression.expression) &&
      node.expression.expression.text === 'router' &&
      ['push', 'replace'].includes(node.expression.name.text)) ||
    (ts.forEachChild(node, navigates) ?? false);
  return reflections.some(navigates);
}

const filesWith = (pattern: RegExp) =>
  [...sources].filter(([, source]) => pattern.test(source)).map(([file]) => file);

describe('書き込みは共有の hook を通す', () => {
  it('成功の案内を出すファイルは、書き込みの hook を使う', () => {
    const offenders = filesWith(SUCCESS_NOTICE).filter(
      file => !WRITE_HOOK.test(sources.get(file)!) && !(file in SUCCESS_WITHOUT_HOOK)
    );
    expect(offenders).toEqual([]);
  });

  it('送信中を isSubmitting で見ない（hook の busy を使う）', () => {
    const offenders = filesWith(IS_SUBMITTING).filter(file => !(file in READS_IS_SUBMITTING));
    expect(offenders).toEqual([]);
  });

  it('反映（onSuccess / onFailure）の中で遷移しない（行き先は successTo / failureTo で宣言する）', () => {
    const offenders = [...sources]
      .filter(([file, source]) => navigatesInReflection(file, source))
      .map(([file]) => file);
    expect(offenders).toEqual([]);
  });

  it('例外の一覧に載るファイルは実在し、今もその例外を要する', () => {
    for (const file of Object.keys(SUCCESS_WITHOUT_HOOK)) {
      const source = sources.get(file);
      expect({ file, calls: SUCCESS_NOTICE.test(source ?? '') }).toEqual({ file, calls: true });
      expect({ file, usesHook: WRITE_HOOK.test(source ?? '') }).toEqual({ file, usesHook: false });
    }
    for (const file of Object.keys(READS_IS_SUBMITTING)) {
      expect({ file, reads: IS_SUBMITTING.test(sources.get(file) ?? '') }).toEqual({
        file,
        reads: true,
      });
    }
  });
});
