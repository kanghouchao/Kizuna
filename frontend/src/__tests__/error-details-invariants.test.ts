import { readdirSync, readFileSync, statSync } from 'fs';
import { join, relative, sep } from 'path';
import ts from 'typescript';

/**
 * 応答の details は項目の誤りだけを運び、画面は鍵で処理を分けない（backend/AGENTS.md の Status codes）。
 * details を読んでよいのは、同じ path の欄へ誤りを写す applyFieldErrors だけなので、それ以外の場所が
 * details という名前のプロパティを読むこと（.details、['details']、分割代入）を構文木で見張る。
 * 応答の data を丸ごと別の関数へ渡してその先で読む形と、名前を計算して引く形は見えない。
 */
const SRC = join(__dirname, '..');

/** details を読んでよい「ファイル#関数」と、その理由。 */
const READS_DETAILS: Record<string, string> = {
  'shared/lib/apiError.ts#applyFieldErrors': 'details を同じ path の欄の誤りとして写す',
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

/** 分割代入が引く名前。引用符で書いた名前（['details'] を含む）も同じに読み、計算した名前は読まない。 */
function keyText(name: ts.Node): string | undefined {
  const key = ts.isComputedPropertyName(name) ? name.expression : name;
  if (ts.isStringLiteralLike(key)) return key.text;
  return ts.isIdentifier(key) && key === name ? key.text : undefined;
}

/** 既存の変数への分割代入の左辺か。構文木では値を作るオブジェクトと同じ形なので、外側へ辿って見分ける。 */
function isAssignmentPattern(node: ts.Node): boolean {
  const parent = node.parent;
  if (ts.isBinaryExpression(parent)) {
    return parent.operatorToken.kind === ts.SyntaxKind.EqualsToken && parent.left === node;
  }
  if (ts.isForOfStatement(parent) || ts.isForInStatement(parent)) {
    return parent.initializer === node;
  }
  return (
    (ts.isPropertyAssignment(parent) ||
      ts.isObjectLiteralExpression(parent) ||
      ts.isArrayLiteralExpression(parent)) &&
    isAssignmentPattern(parent)
  );
}

function isDetailsRead(node: ts.Node): boolean {
  return (
    (ts.isPropertyAccessExpression(node) && node.name.text === 'details') ||
    (ts.isElementAccessExpression(node) &&
      ts.isStringLiteralLike(node.argumentExpression) &&
      node.argumentExpression.text === 'details') ||
    (ts.isBindingElement(node) &&
      ts.isObjectBindingPattern(node.parent) &&
      keyText(node.propertyName ?? node.name) === 'details') ||
    ((ts.isPropertyAssignment(node) || ts.isShorthandPropertyAssignment(node)) &&
      keyText(node.name) === 'details' &&
      isAssignmentPattern(node.parent))
  );
}

/** details を読む箇所を、それを囲む最上位の関数宣言の名前で返す。関数宣言の外なら空文字。 */
function detailsReaders(file: string, source: string): string[] {
  return ts
    .createSourceFile(file, source, ts.ScriptTarget.Latest, true)
    .statements.flatMap(statement => {
      const owner = ts.isFunctionDeclaration(statement) ? (statement.name?.text ?? '') : '';
      const found: string[] = [];
      const visit = (node: ts.Node): void => {
        if (isDetailsRead(node)) found.push(owner);
        ts.forEachChild(node, visit);
      };
      visit(statement);
      return found;
    });
}

const readers = new Set(
  mainFiles(SRC).flatMap(file =>
    detailsReaders(file, readFileSync(file, 'utf8')).map(
      owner => `${relative(SRC, file).split(sep).join('/')}#${owner}`
    )
  )
);

describe('応答の details の鍵で処理を分けない', () => {
  it.each([
    'data.details',
    "data['details']",
    'const { details } = data',
    'const { details: errors } = data',
    "const { 'details': errors } = data",
    "const { ['details']: errors } = data",
    '({ details } = data)',
    '({ details: errors } = data)',
    '({ details: errors = {} } = data)',
    '({ data: { details: errors } } = response)',
    '[{ details: errors }] = responses',
    'for ({ details: errors } of responses) {}',
  ])('%s を details の読み取りと判定する', source => {
    expect(detailsReaders('sample.ts', source)).toEqual(['']);
  });

  it.each([
    'body = { details: errors }',
    'send({ details })',
    '({ body = { details: {} } } = data)',
  ])('%s は details を持つ値を作るだけなので、読み取りと判定しない', source => {
    expect(detailsReaders('sample.ts', source)).toEqual([]);
  });

  it('同じファイルの別の関数の読み取りを区別する', () => {
    const source = 'function a() { return e.details; }\nfunction b() { return e.details?.name; }';
    expect(detailsReaders('sample.ts', source)).toEqual(['a', 'b']);
  });

  it('details を読む関数は、名指した一覧と一致する', () => {
    expect([...readers].sort()).toEqual(Object.keys(READS_DETAILS).sort());
  });
});
