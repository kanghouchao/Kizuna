import { readdirSync, readFileSync, statSync } from 'fs';
import { join, relative, sep } from 'path';
import ts from 'typescript';

/**
 * 応答の details は項目の誤りだけを運び、画面は鍵で処理を分けない（backend/AGENTS.md の Status codes）。
 * details を読んでよいのは、同じ path の欄へ誤りを写す applyFieldErrors だけなので、それ以外のファイルが
 * details という名前のプロパティを読むこと（.details、['details']、分割代入）を構文木で見張る。
 * 応答の data を丸ごと別の関数へ渡してその先で読む形と、名前を計算して引く形は見えない。
 */
const SRC = join(__dirname, '..');

/** details を読んでよいファイルと、その理由。 */
const READS_DETAILS: Record<string, string> = {
  'shared/lib/apiError.ts': 'applyFieldErrors が、details を同じ path の欄の誤りとして写す',
};

function mainFiles(dir: string): string[] {
  return readdirSync(dir).flatMap(entry => {
    const full = join(dir, entry);
    if (statSync(full).isDirectory()) {
      return entry === '__tests__' || entry === 'testing' ? [] : mainFiles(full);
    }
    return /\.tsx?$/.test(entry) && !/\.test\.tsx?$/.test(entry) ? [full] : [];
  });
}

/** 分割代入が引く名前。引用符で書いた名前も同じに読み、計算した名前は読まない。 */
function boundName(element: ts.BindingElement): string | undefined {
  const name = element.propertyName ?? element.name;
  return ts.isIdentifier(name) || ts.isStringLiteralLike(name) ? name.text : undefined;
}

function readsDetails(file: string, source: string): boolean {
  const reads = (node: ts.Node): boolean =>
    (ts.isPropertyAccessExpression(node) && node.name.text === 'details') ||
    (ts.isElementAccessExpression(node) &&
      ts.isStringLiteralLike(node.argumentExpression) &&
      node.argumentExpression.text === 'details') ||
    (ts.isBindingElement(node) &&
      ts.isObjectBindingPattern(node.parent) &&
      boundName(node) === 'details') ||
    (ts.forEachChild(node, reads) ?? false);
  return reads(ts.createSourceFile(file, source, ts.ScriptTarget.Latest, true));
}

const readers = mainFiles(SRC)
  .filter(file => readsDetails(file, readFileSync(file, 'utf8')))
  .map(file => relative(SRC, file).split(sep).join('/'));

describe('応答の details の鍵で処理を分けない', () => {
  it.each([
    'data.details',
    "data['details']",
    'const { details } = data',
    'const { details: errors } = data',
    "const { 'details': errors } = data",
  ])('%s を details の読み取りと判定する', source => {
    expect(readsDetails('sample.ts', source)).toBe(true);
  });

  it('details を読むファイルは、名指した一覧と一致する', () => {
    expect(readers.sort()).toEqual(Object.keys(READS_DETAILS).sort());
  });
});
