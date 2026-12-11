import { expect, test, type APIRequestContext } from '@playwright/test';
import { APP_URL } from '../base-url';
import {
  ADMIN_EMAIL,
  ADMIN_PASSWORD,
  STORE_HEADERS,
  createPermissionRole,
  createShift,
  createStaffAccount,
  createStore,
  findRoleIdByName,
  findStoreIdByDomain,
  getStoreConfig,
  ifMatch,
  loginUser,
  setCastPublication,
  todayInTokyo,
} from '../steps/store-api';

// 目視用のデータ。アカウントは E2E と同じもの（統括 admin@kizuna.test と店長 ADMIN_EMAIL）を作る。
// store1 は全項目を埋め、store2 は何も設定しない（未設定のときの見え方を確かめる店舗）。
const SETUP_ADMIN = 'admin@kizuna.test';

// 画像は文字入りの仮画像を返す外部サービスの URL をそのまま登録する。リポジトリにもストレージにも
// 画像を持たず、文字と寸法を変えればすぐ差し替えられる。和文は描けないので文字は英数字にする。
function placeholder(width: number, height: number, text: string, background = '2b2233'): string {
  return `https://placehold.co/${width}x${height}/${background}/e8d9c0/png?text=${encodeURIComponent(text)}`;
}

function castPhoto(number: number, background: string): string {
  return placeholder(900, 1200, `CAST ${String(number).padStart(2, '0')}\\n900x1200 (3:4)`, background);
}

const CASTS = [
  { photo: castPhoto(1, '3a2a3f'), name: '美咲', age: 24, height: 158, introduction: 'はじめまして。お話しするのが大好きです。\nお仕事帰りに、ふらっと立ち寄ってくださいね。' },
  { photo: castPhoto(2, '2f3a4a'), name: 'あやか', age: 22, height: 162, introduction: '笑顔がチャームポイントと言われます。\nワインとゴルフのお話なら任せてください。' },
  { photo: castPhoto(3, '3f3a2a'), name: '玲奈', age: 27, height: 165, bust: 86, waist: 58, hip: 87, introduction: '落ち着いた雰囲気でゆっくりお話ししたい方、ぜひ。\n日本酒を勉強中です。' },
  { photo: castPhoto(4, '2a3f3a'), name: 'ゆい', age: 21, height: 154 },
  { photo: castPhoto(5, '4a2f3a'), name: '七海', introduction: '海の近くで育ちました。旅行のお話を聞くのが好きです。' },
  { photo: castPhoto(6, '3a3f2a'), name: 'さくら', age: 25, height: 160, bust: 84, waist: 57, hip: 85 },
  { photo: castPhoto(7, '2a2f4a'), name: '麗', age: 29, height: 168, introduction: '銀座は 5 年目になります。\nお酒の選び方に迷ったら、お気軽にお尋ねください。' },
  { photo: castPhoto(8, '4a3a2f'), name: 'かれん', age: 23, height: 156 },
  { photo: castPhoto(9, '2f4a3a'), name: 'みお', introduction: '映画と猫の話になると止まりません。' },
  { photo: castPhoto(10, '3f2a4a'), name: '凛', age: 26, height: 163, bust: 85, waist: 58, hip: 86, introduction: '静かに飲みたい夜に、隣でお付き合いします。' },
  { photo: castPhoto(11, '4a2a2a'), name: 'アナスタシア・クリスティーナ', age: 24, height: 170, introduction: '名前が長いときの折り返しを確かめるためのキャストです。' },
  // 写真の無いキャスト（写真が無いときの枠を確かめる）
  { photo: undefined, name: 'ひなた', age: 20, height: 152 },
];

const ARTICLES = [
  { title: '年末年始の営業について', body: '12 月 31 日から 1 月 3 日まで休業いたします。\n新年は 1 月 4 日 20:00 より通常どおり営業いたします。', cover: true },
  { title: '新人キャスト入店のお知らせ', body: '今月、新しいキャストが 3 名入店いたしました。\nキャスト一覧よりプロフィールをご覧ください。', cover: false },
  { title: '店内改装が完了しました', body: 'ソファ席を増やし、照明を落ち着いた色に改めました。\nより寛いでお過ごしいただけます。', cover: false },
];

const REVIEWS = [
  { display_name: 'T.K', body: '接客がとても丁寧で、初めてでも落ち着いて過ごせました。\nまた伺います。' },
  { display_name: '銀座の常連', body: '内装が上品で、接待にも安心して使えます。' },
  { display_name: 'M', body: 'キャストの皆さんの会話の引き出しが多く、あっという間の 2 時間でした。料金の説明も最初に分かりやすくしてもらえたので、会計で驚くこともありませんでした。' },
];

async function post(
  request: APIRequestContext,
  token: string,
  path: string,
  data: unknown,
  expected = 201,
  extraHeaders: Record<string, string> = {},
) {
  const response = await request.post(path, {
    headers: { ...STORE_HEADERS, Authorization: `Bearer ${token}`, ...extraHeaders },
    data,
  });
  expect(response.status(), `${path}: ${await response.text()}`).toBe(expected);
  return response.json();
}

async function put(
  request: APIRequestContext,
  token: string,
  path: string,
  data: unknown,
  extraHeaders: Record<string, string> = {},
) {
  const response = await request.put(path, {
    headers: { ...STORE_HEADERS, Authorization: `Bearer ${token}`, ...extraHeaders },
    data,
  });
  expect(response.status(), `${path}: ${await response.text()}`).toBe(200);
  return response.json();
}

function dayFromToday(offset: number): string {
  const date = new Date(`${todayInTokyo()}T00:00:00Z`);
  date.setUTCDate(date.getUTCDate() + offset);
  return date.toISOString().slice(0, 10);
}

test('目視用のデータを投入する', async ({ request }) => {
  const setup = await request.post(`${APP_URL}/api/auth/initial-setup`, {
    data: { email: SETUP_ADMIN, password: ADMIN_PASSWORD, display_name: '統括' },
  });
  expect(setup.ok(), await setup.text()).toBeTruthy();
  const admin = await loginUser(request, SETUP_ADMIN, ADMIN_PASSWORD);

  await createStore(request, admin, { name: 'CLUB 月華 銀座本店', short_name: '月華', domain: 'store1.kizuna.test' });
  await createStore(request, admin, { name: 'ラウンジ 未設定', short_name: '未設定', domain: 'store2.kizuna.test' });
  const storeIds = [
    Number(await findStoreIdByDomain(request, admin, 'store1.kizuna.test')),
    Number(await findStoreIdByDomain(request, admin, 'store2.kizuna.test')),
  ];
  // 記事と口コミの権限は店長の既定に依らず、専用のロールで足す
  const content = await createPermissionRole(request, admin, '目視用の掲載担当', [
    'ARTICLE_MANAGE',
    'REVIEW_VIEW',
    'REVIEW_MANAGE',
    'REVIEW_MODERATE',
  ]);
  await createStaffAccount(request, admin, {
    email: ADMIN_EMAIL,
    password: ADMIN_PASSWORD,
    displayName: '田中 花子',
    roleIds: [await findRoleIdByName(request, admin, '店長'), content],
    storeIds,
  });
  const token = await loginUser(request, ADMIN_EMAIL, ADMIN_PASSWORD);

  await put(request, token, '/api/config', {
    logo_url: placeholder(360, 96, 'LOGO 360x96', '16141c'),
    banner_url: placeholder(1600, 700, 'BANNER\\n1600x700', '3a2233'),
    mv_url: placeholder(1600, 900, 'MAIN VISUAL\\n1600x900 (16:9)', '22303a'),
    mv_type: 'image',
    catch_copy: '今宵、月の華が咲く。\n銀座で過ごす、上質な時間。',
    description: '銀座の中心に佇む、大人のための社交場。\n落ち着いた空間と洗練されたおもてなしで、特別なひとときをお届けします。',
    address: '東京都中央区銀座 0-0-0 月華ビル 5F',
    phone: '03-0000-0000',
    business_hours: '20:00 〜 LAST',
    pricing_description: 'セット料金 60分 10,000円〜\n延長 30分 6,000円\n指名料 3,000円\nサービス料・消費税を別途申し受けます。',
    partner_links: [
      { name: 'ナイトワーク求人ナビ', url: 'https://example.com/partner-a' },
      { name: '銀座ナイトガイド', url: 'https://example.com/partner-b' },
    ],
    access_note: '銀座駅 A0 出口より徒歩 3 分',
    sns_links: [
      { platform: 'x', url: 'https://example.com/x', label: 'X' },
      { platform: 'instagram', url: 'https://example.com/ig', label: 'Instagram' },
    ],
  }, ifMatch((await getStoreConfig(request, token)).version as number));

  const castIds: string[] = [];
  for (const [index, { photo, ...cast }] of CASTS.entries()) {
    const created = await post(request, token, '/api/casts', {
      ...cast,
      started_on: todayInTokyo(),
      display_order: index,
      ...(photo ? { photo_url: photo } : {}),
    });
    await setCastPublication(request, token, created.id, 'PUBLISHED');
    castIds.push(created.id);
  }

  // 今日から 7 日分。日ごとに出勤する顔ぶれと時間帯をずらす
  for (let day = 0; day < 7; day += 1) {
    for (const [index, castId] of castIds.entries()) {
      if ((index + day) % 3 === 0) continue;
      await createShift(request, token, {
        castId,
        workDate: dayFromToday(day),
        startTime: index % 2 === 0 ? '20:00:00' : '18:00:00',
        endTime: index % 2 === 0 ? '02:00:00' : '23:00:00',
        status: 'CONFIRMED',
      });
    }
  }

  const cover = placeholder(1200, 630, 'ARTICLE COVER\\n1200x630', '3a3322');
  for (const [index, article] of ARTICLES.entries()) {
    const created = await post(request, token, '/api/articles', {
      title: article.title,
      body: article.body,
      ...(article.cover ? { cover_image_url: cover } : {}),
    });
    // 作成の応答は版を返さない。作成直後の版は 0
    await put(
      request,
      token,
      `/api/articles/${created.id}/publication`,
      {
        published: true,
        publish_from: new Date(Date.now() - (index + 1) * 86_400_000).toISOString(),
      },
      ifMatch(0),
    );
  }

  for (const [index, review] of REVIEWS.entries()) {
    const key = `demo-${index}`;
    const received = (
      await post(request, token, '/api/reviews', {
        ...review,
        received_via: 'PAPER',
        received_at: new Date(Date.now() - (index + 2) * 86_400_000).toISOString(),
        dedupe_key: key,
      })
    ).review;
    const base = `/api/reviews/${received.id}`;
    const approved = (
      await post(
        request,
        token,
        `${base}/decisions`,
        { decision: 'APPROVE', reason: '内容を確認', dedupe_key: `${key}-approve` },
        200,
        ifMatch(received.version),
      )
    ).review;
    const permitted = (
      await post(
        request,
        token,
        `${base}/permissions`,
        { basis_type: 'WRITTEN', granted_at: new Date().toISOString(), evidence_note: '書面で掲載を確認', dedupe_key: `${key}-grant` },
        201,
        ifMatch(approved.version),
      )
    ).review;
    await put(
      request,
      token,
      `${base}/publication`,
      {
        published: true,
        publish_from: new Date(Date.now() - 60_000).toISOString(),
        dedupe_key: `${key}-publish`,
      },
      ifMatch(permitted.version),
    );
  }
});
