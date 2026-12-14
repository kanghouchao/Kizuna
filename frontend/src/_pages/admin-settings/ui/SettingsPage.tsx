'use client';

import { useState } from 'react';
import { SystemConfigResponse, systemConfigService } from '@/entities/system-config';
import { cn, useResource, useVersionedWrite } from '@/shared/lib';
import {
  Badge,
  Button,
  Card,
  Input,
  RegionError,
  Textarea,
  VersionConflictNotice,
} from '@/shared/ui';

type ConfigGroup = {
  [category: string]: SystemConfigResponse[];
};

export default function SystemSettingsPage() {
  const {
    data: configs,
    setData: setConfigs,
    isLoading: loading,
    failure,
    reload: fetchConfigs,
  } = useResource(() => systemConfigService.getAllConfigs());
  const [editingKey, setEditingKey] = useState<string | null>(null);
  const [editValue, setEditValue] = useState('');
  const writer = useVersionedWrite(fetchConfigs);
  const saving = writer.busy;
  // 送信中・競合中に別の設定へ移すと、入力が消え、競合の案内が送っていない設定へ移る
  const switchLocked = saving || writer.conflict;

  const handleEdit = (config: SystemConfigResponse) => {
    if (switchLocked) return;
    setEditingKey(config.config_key ?? null);
    // 秘匿設定は現在値を取得できないため空欄から入力する
    setEditValue(config.secret ? '' : config.config_value || '');
  };

  const handleCancel = () => {
    setEditingKey(null);
    setEditValue('');
  };

  // 版は設定ごとに持つ。送信時に一覧の行から引くので、保存の応答で差し替えた版が同じ設定の次の保存に乗る
  const handleSave = async () => {
    const config = configs?.find(c => c.config_key === editingKey);
    if (!config) return;
    const configKey = config.config_key;
    await writer.write(
      () =>
        systemConfigService.updateConfig(configKey, { config_value: editValue }, config.version),
      {
        success: '設定を更新しました',
        failure: '設定の更新に失敗しました',
        onSuccess: updated => {
          // 更新できた 1 件だけを応答で差し替える。一覧ごと取り直すと編集中の欄が読み込み表示で消える
          setConfigs(
            prev => prev?.map(c => (c.config_key === configKey ? { ...c, ...updated } : c)) ?? null
          );
          setEditingKey(null);
        },
      }
    );
  };

  // 版が古いときは入力を残して案内を出す。取り直して編集を閉じるのは、利用者が読み込みかキャンセルを押してから
  const reloadAndClose = async () => {
    await writer.reload();
    handleCancel();
  };

  // カテゴリごとにグループ化
  const groupedConfigs: ConfigGroup = (configs ?? []).reduce((acc, config) => {
    const category = config.category || 'その他';
    if (!acc[category]) {
      acc[category] = [];
    }
    acc[category].push(config);
    return acc;
  }, {} as ConfigGroup);

  if (loading) {
    return <div className="p-8 text-center text-muted-foreground">読み込み中...</div>;
  }

  return (
    <div className="space-y-8">
      <div>
        <h1 className="text-2xl font-bold text-foreground">システム設定</h1>
        <p className="mt-2 text-sm text-muted-foreground">
          プラットフォーム全体の共通設定を管理します。変更は即座に反映される場合があります。
        </p>
      </div>

      {/* 読めなかった一覧を残すと「設定項目がありません」に化ける */}
      {failure !== null ? (
        <Card className="p-8">
          <RegionError
            message="設定の取得に失敗しました"
            onRetry={() => void fetchConfigs()}
            className="justify-center"
          />
        </Card>
      ) : Object.keys(groupedConfigs).length === 0 ? (
        <Card className="p-8 text-center text-muted-foreground">設定項目がありません。</Card>
      ) : (
        Object.entries(groupedConfigs).map(([category, items]) => (
          <Card key={category} className="gap-0 overflow-hidden py-0">
            <div className="px-6 py-4 border-b flex items-center justify-between">
              <h3 className="text-lg font-medium text-foreground">{category}</h3>
              <Badge
                variant="outline"
                className="border-transparent bg-primary/10 text-primary-strong"
              >
                {items.length} 項目
              </Badge>
            </div>
            <ul className="divide-y">
              {items.map(config => (
                <li key={config.config_key} className="p-6">
                  <div className="flex flex-col md:flex-row md:items-start md:justify-between gap-4">
                    <div className="flex-1 min-w-0">
                      <div className="flex items-center gap-2">
                        <span className="text-sm font-medium text-foreground">
                          {config.config_key}
                        </span>
                        {config.description && (
                          <span className="text-xs text-muted-foreground ml-2">
                            {config.description}
                          </span>
                        )}
                      </div>

                      {editingKey === config.config_key ? (
                        <div className="mt-3">
                          {config.secret ? (
                            <Input
                              type="password"
                              value={editValue}
                              onChange={e => setEditValue(e.target.value)}
                              placeholder="新しい値を入力"
                            />
                          ) : config.value_type === 'NUMBER' ? (
                            <Input
                              type="number"
                              value={editValue}
                              onChange={e => setEditValue(e.target.value)}
                            />
                          ) : (
                            <Textarea
                              value={editValue}
                              onChange={e => setEditValue(e.target.value)}
                              rows={3}
                            />
                          )}
                          <div className="mt-2 flex justify-end gap-2">
                            <Button
                              variant="outline"
                              size="sm"
                              onClick={() =>
                                writer.conflict ? void reloadAndClose() : handleCancel()
                              }
                              disabled={saving}
                            >
                              キャンセル
                            </Button>
                            <Button
                              size="sm"
                              onClick={() => void handleSave()}
                              disabled={saving || writer.conflict}
                            >
                              {saving ? '保存中...' : '保存'}
                            </Button>
                          </div>
                          {writer.conflict && (
                            <VersionConflictNotice
                              className="mt-3"
                              busy={saving}
                              onLoad={() => void reloadAndClose()}
                            />
                          )}
                        </div>
                      ) : (
                        <div
                          className={cn(
                            'mt-2 text-sm text-foreground break-all font-mono p-2 rounded border',
                            switchLocked ? 'cursor-not-allowed' : 'cursor-pointer'
                          )}
                          onClick={() => handleEdit(config)}
                          title="クリックして編集"
                        >
                          {config.secret ? (
                            <span className="text-muted-foreground italic">(秘匿設定)</span>
                          ) : (
                            config.config_value || (
                              <span className="text-muted-foreground italic">(未設定)</span>
                            )
                          )}
                        </div>
                      )}
                    </div>

                    {editingKey !== config.config_key && (
                      <div className="shrink-0">
                        <Button
                          variant="ghost"
                          size="sm"
                          className="text-primary-strong"
                          disabled={switchLocked}
                          onClick={() => handleEdit(config)}
                        >
                          編集
                        </Button>
                      </div>
                    )}
                  </div>
                </li>
              ))}
            </ul>
          </Card>
        ))
      )}
    </div>
  );
}
