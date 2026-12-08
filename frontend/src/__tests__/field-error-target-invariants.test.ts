import { readdirSync, readFileSync, statSync } from 'fs';
import { join, relative, sep } from 'path';
import ts from 'typescript';

/**
 * 書き込みに form を渡すフォームの欄は、条件付きで描かない。react-hook-form は描かれなくなった欄も登録したまま持つので、
 * 隠れた欄を名指す details は「欄に出せた」と数えられ、案内も欄の誤りも見えないまま失敗が消える。
 * ファイルの字面を構文木として読むだけで、条件が実際に切り替わるか（prop で固定か）は判らない。それは下の一覧の理由で述べる。
 */
const SRC = join(__dirname, '..');
const LAYERS = ['_pages', 'widgets', 'features'];

/** 条件付きの欄を持ってよいファイルと、その条件が書き込みの応答の間に切り替わらない理由。 */
const CONDITIONAL_FIELD_ALLOWED: Record<string, string> = {
  'features/staff-management/ui/GrantForm.tsx':
    'profile の欄は prop で決まり描画中に切り替わらない。form を渡す StaffCreatePage と ServiceIdentityCreatePage は profile を常に渡し、editingName を渡さない',
  '_pages/store-orders/ui/OrderCompletionPage.tsx':
    '利用ポイントの欄は送った値が 0 より大きい間 usePoints > 0 で描かれ続け、details の use_points はその値を送ったときだけ返る。フォームを外す条件（播種・終端）は取り直しでしか動かず、書き込みの間に取り直しは始まらない',
  '_pages/store-media/ui/MediumNameModal.tsx':
    '削除済み（gone）の間は送信の form ごと外すので、欄が隠れている間に送った書き込みは無い。gone へ移す 404 は details を持たない',
  '_pages/store-shifts/ui/ShiftFormModal.tsx':
    '公開の欄を隠す editing は prop で、替えるのは ShiftsPage の openAdd / openEdit だけ。どちらもモーダルの背後の操作で開いている間は押せず、送信中は閉じないので、応答の間に切り替わらない',
  '_pages/admin-benefit-rules/ui/BenefitRuleFormModal.tsx':
    '点数の欄は種別で入れ替わるが、種別は送信中に選べない。欄ごと外すのは編集の 404 の取り直しと競合の案内からの読み込みだけで、どちらも欄に出し切れる details を伴わない',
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
    ts.createSourceFile(file, readFileSync(file, 'utf8'), ts.ScriptTarget.Latest, true),
  ])
);

function nodes(root: ts.Node): ts.Node[] {
  const found: ts.Node[] = [];
  const visit = (node: ts.Node) => {
    found.push(node);
    ts.forEachChild(node, visit);
  };
  visit(root);
  return found;
}

const nameOf = (node: ts.Node | undefined) =>
  node &&
  (ts.isIdentifier(node)
    ? node.text
    : ts.isPropertyAccessExpression(node)
      ? node.name.text
      : undefined);

const propertyNames = (object: ts.ObjectLiteralExpression) =>
  object.properties.map(property => property.name && nameOf(property.name));

/**
 * 対象: failure と form を併せ持つ object（書き込みの options）を書くファイルと、useForm を呼んで FieldErrorTarget の型で
 * 親へ form を渡すファイル。別の型で親へ渡す form と、別のファイルの部品が描く欄は見えない（profile.fields のように
 * 呼び出し側が組む欄は、その字面のあるファイルでだけ見る）。
 */
function isInScope(source: ts.SourceFile): boolean {
  const all = nodes(source);
  const passesFormToWrite = all.some(
    node =>
      ts.isObjectLiteralExpression(node) &&
      propertyNames(node).includes('failure') &&
      propertyNames(node).includes('form')
  );
  const handsFormUp =
    all.some(node => ts.isCallExpression(node) && nameOf(node.expression) === 'useForm') &&
    all.some(node => ts.isTypeReferenceNode(node) && nameOf(node.typeName) === 'FieldErrorTarget');
  return passesFormToWrite || handsFormUp;
}

/**
 * 欄は control 属性を持つ要素（FormField / Controller 等）、control を引数に取る呼び出し、register の呼び出し。条件は三項の分岐、
 * && / || / ?? の右辺、if / switch の中、同じブロックで先に return し得る if の後ろ。.map / .filter で数が変わる欄、
 * 変数へ退避した要素を後で条件付きで置く形、フォームを持つ部品そのものの条件付き mount は見ない。
 */
function isField(node: ts.Node): boolean {
  if (ts.isJsxOpeningElement(node) || ts.isJsxSelfClosingElement(node))
    return node.attributes.properties.some(
      attribute => ts.isJsxAttribute(attribute) && nameOf(attribute.name) === 'control'
    );
  if (ts.isCallExpression(node))
    return (
      isFormRegister(node.expression) ||
      node.arguments.some(argument => nameOf(argument) === 'control')
    );
  return false;
}

// xxxApi.register のような同名の API 呼び出しは欄ではない
const isFormRegister = (callee: ts.Expression) =>
  ts.isIdentifier(callee)
    ? callee.text === 'register'
    : ts.isPropertyAccessExpression(callee) &&
      callee.name.text === 'register' &&
      nameOf(callee.expression) === 'form';

// 入れ子の関数（useEffect の中など）の return はこのブロックを抜けない
const returnsEarly = (statement: ts.Statement) =>
  ts.isIfStatement(statement) &&
  nodes(statement).some(
    node =>
      ts.isReturnStatement(node) &&
      ts.findAncestor(node, ancestor => ancestor === statement || ts.isFunctionLike(ancestor)) ===
        statement
  );

function isConditional(field: ts.Node): boolean {
  for (let child = field, parent = field.parent; parent; child = parent, parent = parent.parent) {
    if (ts.isConditionalExpression(parent) && child !== parent.condition) return true;
    if (
      ts.isBinaryExpression(parent) &&
      child === parent.right &&
      [
        ts.SyntaxKind.AmpersandAmpersandToken,
        ts.SyntaxKind.BarBarToken,
        ts.SyntaxKind.QuestionQuestionToken,
      ].includes(parent.operatorToken.kind)
    )
      return true;
    if (ts.isIfStatement(parent) && child !== parent.expression) return true;
    if (ts.isCaseClause(parent) || ts.isDefaultClause(parent)) return true;
    if (ts.isBlock(parent) || ts.isSourceFile(parent)) {
      const before = parent.statements.slice(0, parent.statements.indexOf(child as ts.Statement));
      if (before.some(returnsEarly)) return true;
    }
  }
  return false;
}

function conditionalFields(source: ts.SourceFile): string[] {
  return nodes(source)
    .filter(node => isField(node) && isConditional(node))
    .map(node => `${source.getLineAndCharacterOfPosition(node.getStart()).line + 1}`);
}

const inScope = [...sources].filter(([, source]) => isInScope(source));

describe('書き込みに form を渡すフォームの欄は、条件付きで描かない', () => {
  it('条件付きの欄を持つファイルは、理由とともに一覧に載る', () => {
    const offenders = inScope
      .filter(([file]) => !(file in CONDITIONAL_FIELD_ALLOWED))
      .flatMap(([file, source]) => conditionalFields(source).map(line => `${file}:${line}`));
    expect(offenders).toEqual([]);
  });

  it('一覧に載るファイルは実在して対象であり、今も条件付きの欄を持つ', () => {
    for (const file of Object.keys(CONDITIONAL_FIELD_ALLOWED)) {
      const source = sources.get(file);
      expect({ file, inScope: source !== undefined && isInScope(source) }).toEqual({
        file,
        inScope: true,
      });
      expect({ file, conditional: conditionalFields(source!).length > 0 }).toEqual({
        file,
        conditional: true,
      });
    }
  });
});
