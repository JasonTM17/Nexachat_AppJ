import { useCallback, useEffect, useRef, useState } from 'react';
import { Link } from 'react-router-dom';
import {
  api,
  ApiException,
  e2eeConversationDetailPath,
  e2eeConversationDisablePath,
  e2eeConversationsPath,
  e2eeDeviceRevokePath,
  e2eeDevicesPath,
  e2eeOverCapPath,
  e2eePolicyHistoryPath,
  e2eeUserRevokeAllPath,
  type E2eeAdminSnapshot,
  type E2eeConversationDetail,
  type E2eeConversationDeviceSummary,
  type E2eeConversationMemberDevices,
  type E2eeConversationRevocationSummary,
  type E2eeConversationState,
  type E2eeConversationSummary,
  type E2eeDeviceRosterEntry,
  type E2eeDeviceStatus,
  type E2eeOverCapPage,
  type E2eeOverCapUser,
  type E2eePolicyHistoryEntry,
  type E2eeRevokeAllResult,
  type Page,
} from '../api';
import { useSession } from '../auth';
import { useUnsavedChangesWarning } from '../hooks/useUnsavedChangesWarning';
import { ROLE_KEYS, labelFromMap, useI18n } from '../i18n';
import { expectPage, expectRecord, isRecord, malformedResponse } from '../lib/shape';
import {
  UUID_RE,
  enumParam,
  pageParam,
  textParam,
  useUrlDraft,
  useUrlState,
  uuidParam,
} from '../lib/url-state';
import {
  Chip,
  ConfirmDialog,
  Drawer,
  Empty,
  ErrorBlock,
  Loading,
  Pager,
  Toast,
  fmtNum,
  fmtTime,
  useApiErrorMessage,
  useToast,
} from '../components/ui';

type TriState = 'inherit' | 'on' | 'off';

const PAGE_SIZE = 25;
const SEARCH_DEBOUNCE_MS = 300;

function toTriState(val: boolean | null): TriState {
  if (val === true) return 'on';
  if (val === false) return 'off';
  return 'inherit';
}

function fromTriState(val: TriState): boolean | null {
  if (val === 'on') return true;
  if (val === 'off') return false;
  return null;
}

function normalizeOverCap(value: unknown, fallbackMax: number): E2eeOverCapPage {
  const raw = expectRecord<Record<string, unknown>>(value, 'e2ee over-cap');
  const page = expectPage<E2eeOverCapUser>(value, 'e2ee over-cap');
  return {
    ...page,
    maxActiveDevices:
      typeof raw.maxActiveDevices === 'number' && Number.isFinite(raw.maxActiveDevices)
        ? raw.maxActiveDevices
        : fallbackMax,
    items: page.items.map((user) => ({
      ...user,
      devices: Array.isArray(user.devices) ? user.devices : [],
    })),
  };
}

function normalizeConversationDetail(value: unknown): E2eeConversationDetail {
  const raw = expectRecord<Record<string, unknown>>(value, 'e2ee conversation detail');
  const deviceSummary = expectRecord<Record<string, unknown>>(raw.deviceSummary, 'e2ee conversation detail');
  const revocationSummary = expectRecord<Record<string, unknown>>(raw.revocationSummary, 'e2ee conversation detail');
  if (!Array.isArray(raw.members)) throw malformedResponse('e2ee conversation detail');
  const members = raw.members.map((member) => {
    const m = expectRecord<Record<string, unknown>>(member, 'e2ee conversation detail');
    if (!Array.isArray(m.devices)) throw malformedResponse('e2ee conversation detail');
    if (m.devices.some((device) => !isRecord(device))) throw malformedResponse('e2ee conversation detail');
    return {
      ...(m as unknown as E2eeConversationMemberDevices),
      devices: m.devices as unknown as E2eeConversationMemberDevices['devices'],
    };
  });
  return {
    ...(raw as unknown as E2eeConversationDetail),
    members,
    deviceSummary: deviceSummary as unknown as E2eeConversationDeviceSummary,
    revocationSummary: revocationSummary as unknown as E2eeConversationRevocationSummary,
  };
}

function normalizeRevokeAll(value: unknown): E2eeRevokeAllResult {
  const raw = expectRecord<Record<string, unknown>>(value, 'e2ee revoke-all');
  if (typeof raw.revokedCount !== 'number' || !Number.isFinite(raw.revokedCount)) {
    throw malformedResponse('e2ee revoke-all');
  }
  return {
    userId: typeof raw.userId === 'string' ? raw.userId : '',
    revokedCount: raw.revokedCount,
    revokedDeviceIds: Array.isArray(raw.revokedDeviceIds)
      ? raw.revokedDeviceIds.filter((id): id is string => typeof id === 'string')
      : [],
    revokedAt: typeof raw.revokedAt === 'string' ? raw.revokedAt : null,
  };
}

function normalizeSnapshot(value: unknown): E2eeAdminSnapshot {
  if (!isRecord(value) || !isRecord(value.settings) || !isRecord(value.overview)) {
    throw malformedResponse('e2ee snapshot');
  }
  return value as unknown as E2eeAdminSnapshot;
}

const E2EE_URL_PARAMS = {
  convState: enumParam(['ENABLED', 'DISABLED', 'ALL'] as const, 'ENABLED'),
  convVersion: enumParam(['', '1', '2'] as const, ''),
  convQ: textParam('', 100),
  convPage: pageParam(),
  convDetail: uuidParam(),
  devStatus: enumParam(['ACTIVE', 'REVOKED', 'ALL'] as const, 'ACTIVE'),
  devV2: enumParam(['', 'true', 'false'] as const, ''),
  devUser: uuidParam(),
  devDevice: uuidParam(),
  devQ: textParam('', 100),
  devPage: pageParam(),
  overQ: textParam('', 100),
  overPage: pageParam(),
  histPage: pageParam(),
};

type DeviceRevokeTarget = {
  id: string;
  fingerprint: string;
  supportsV2?: boolean;
  userId?: string;
  userName?: string | null;
};

export default function E2eePage() {
  const { t } = useI18n();
  const { isAdmin, loading: sessionLoading } = useSession();
  const formatError = useApiErrorMessage();
  const toast = useToast();

  const [snapshot, setSnapshot] = useState<E2eeAdminSnapshot | null>(null);
  const [loadError, setLoadError] = useState<unknown>(null);
  const [refreshing, setRefreshing] = useState(false);
  const [conflict, setConflict] = useState(false);
  const [actionError, setActionError] = useState<unknown>(null);

  const [activationMode, setActivationMode] = useState<TriState>('inherit');
  const [settingsUiMode, setSettingsUiMode] = useState<TriState>('inherit');
  const [requireV2, setRequireV2] = useState(false);
  const [maxActiveDevices, setMaxActiveDevices] = useState('10');

  const [url, updateUrl] = useUrlState(E2EE_URL_PARAMS);
  const convState = url.convState as E2eeConversationState;
  const convVersion = url.convVersion as '' | '1' | '2';
  const convPage = Number(url.convPage);
  const deviceStatus = url.devStatus as E2eeDeviceStatus;
  const deviceV2 = url.devV2 as '' | 'true' | 'false';
  const devicePage = Number(url.devPage);
  const overPage = Number(url.overPage);
  const histPage = Number(url.histPage);

  const commitConvSearch = useCallback(
    (value: string) => updateUrl({ convQ: value, convPage: '0' }, { replace: true }),
    [updateUrl],
  );
  const commitDeviceUser = useCallback(
    (value: string) => {
      const trimmed = value.trim();
      if (trimmed !== '' && !UUID_RE.test(trimmed)) {
        if (url.devPage !== '0') updateUrl({ devPage: '0' }, { replace: true });
        return;
      }
      updateUrl({ devUser: trimmed, devPage: '0' }, { replace: true });
    },
    [updateUrl, url.devPage],
  );
  const commitDeviceId = useCallback(
    (value: string) => {
      const trimmed = value.trim();
      if (trimmed !== '' && !UUID_RE.test(trimmed)) {
        if (url.devPage !== '0') updateUrl({ devPage: '0' }, { replace: true });
        return;
      }
      updateUrl({ devDevice: trimmed, devPage: '0' }, { replace: true });
    },
    [updateUrl, url.devPage],
  );
  const commitDeviceSearch = useCallback(
    (value: string) => updateUrl({ devQ: value, devPage: '0' }, { replace: true }),
    [updateUrl],
  );
  const commitOverSearch = useCallback(
    (value: string) => updateUrl({ overQ: value, overPage: '0' }, { replace: true }),
    [updateUrl],
  );
  const convSearchDraft = useUrlDraft(url.convQ, commitConvSearch, SEARCH_DEBOUNCE_MS);
  const deviceUserDraft = useUrlDraft(url.devUser, commitDeviceUser, SEARCH_DEBOUNCE_MS);
  const deviceIdDraft = useUrlDraft(url.devDevice, commitDeviceId, SEARCH_DEBOUNCE_MS);
  const deviceSearchDraft = useUrlDraft(url.devQ, commitDeviceSearch, SEARCH_DEBOUNCE_MS);
  const overSearchDraft = useUrlDraft(url.overQ, commitOverSearch, SEARCH_DEBOUNCE_MS);
  const convSearch = convSearchDraft.value;
  const setConvSearch = convSearchDraft.setValue;
  const deviceUserId = deviceUserDraft.value;
  const setDeviceUserId = deviceUserDraft.setValue;
  const deviceIdInput = deviceIdDraft.value;
  const setDeviceIdInput = deviceIdDraft.setValue;
  const deviceSearch = deviceSearchDraft.value;
  const setDeviceSearch = deviceSearchDraft.setValue;
  const overSearch = overSearchDraft.value;
  const setOverSearch = overSearchDraft.setValue;
  const debouncedConvSearch = url.convQ.trim();
  const debouncedDeviceUserId = url.devUser.trim();
  const debouncedDeviceId = url.devDevice.trim();
  const debouncedDeviceSearch = url.devQ.trim();
  const debouncedOverSearch = url.overQ.trim();
  const deviceUserTrimmed = deviceUserId.trim();
  const deviceIdTrimmed = deviceIdInput.trim();
  const deviceUserIdInvalid = deviceUserTrimmed !== '' && !UUID_RE.test(deviceUserTrimmed);
  const deviceIdInvalid = deviceIdTrimmed !== '' && !UUID_RE.test(deviceIdTrimmed);

  const setConvPage = useCallback(
    (page: number) => updateUrl({ convPage: String(Math.max(0, page)) }),
    [updateUrl],
  );
  const setDevicePage = useCallback(
    (page: number) => updateUrl({ devPage: String(Math.max(0, page)) }),
    [updateUrl],
  );
  const setOverPage = useCallback(
    (page: number) => updateUrl({ overPage: String(Math.max(0, page)) }),
    [updateUrl],
  );
  const setHistPage = useCallback(
    (page: number) => updateUrl({ histPage: String(Math.max(0, page)) }),
    [updateUrl],
  );

  const [conversations, setConversations] = useState<Page<E2eeConversationSummary> | null>(null);
  const [convLoading, setConvLoading] = useState(false);
  const [convError, setConvError] = useState<unknown>(null);

  const [devices, setDevices] = useState<Page<E2eeDeviceRosterEntry> | null>(null);
  const [deviceLoading, setDeviceLoading] = useState(false);
  const [deviceError, setDeviceError] = useState<unknown>(null);

  const [overCap, setOverCap] = useState<E2eeOverCapPage | null>(null);
  const [overLoading, setOverLoading] = useState(false);
  const [overError, setOverError] = useState<unknown>(null);

  const [history, setHistory] = useState<Page<E2eePolicyHistoryEntry> | null>(null);
  const [historyLoading, setHistoryLoading] = useState(false);
  const [historyError, setHistoryError] = useState<unknown>(null);

  const [convDetail, setConvDetail] = useState<E2eeConversationDetail | null>(null);
  const [convDetailLoading, setConvDetailLoading] = useState(false);
  const [convDetailError, setConvDetailError] = useState<unknown>(null);

  const [confirmSave, setConfirmSave] = useState(false);
  const [disableTarget, setDisableTarget] = useState<E2eeConversationSummary | null>(null);
  const [revokeDeviceTarget, setRevokeDeviceTarget] = useState<DeviceRevokeTarget | null>(null);
  const [revokeAllTarget, setRevokeAllTarget] = useState<E2eeOverCapUser | null>(null);
  const [busy, setBusy] = useState(false);

  const refreshRequest = useRef(0);
  const convRequest = useRef(0);
  const deviceRequest = useRef(0);
  const overRequest = useRef(0);
  const historyRequest = useRef(0);
  const detailRequest = useRef(0);
  const conflictBaseline = useRef<E2eeAdminSnapshot['settings'] | null>(null);
  const snapshotRef = useRef<E2eeAdminSnapshot | null>(null);
  const loadedConvPage = useRef(0);
  const loadedDevicePage = useRef(0);
  const loadedOverPage = useRef(0);
  const loadedHistPage = useRef(0);
  const loadedConvQuery = useRef('');
  const loadedDeviceQuery = useRef('');
  const loadedOverQuery = useRef('');

  const adoptSettings = useCallback((next: E2eeAdminSnapshot) => {
    snapshotRef.current = next;
    setSnapshot(next);
    setActivationMode(toTriState(next.settings.activationOverride));
    setSettingsUiMode(toTriState(next.settings.settingsUiOverride));
    setRequireV2(next.settings.requireV2);
    setMaxActiveDevices(String(next.settings.maxActiveDevices));
  }, []);

  const loadSnapshot = useCallback(() => {
    const req = ++refreshRequest.current;
    // Merge against the pre-mutation baseline when a conflict reload requested
    // it, otherwise against the last rendered server snapshot: Refresh must
    // never silently discard unsaved policy edits (same rule as SocialPage).
    const before = conflictBaseline.current || snapshotRef.current?.settings || null;
    setLoadError(null);
    setRefreshing(true);
    api<unknown>('/api/v1/admin/e2ee')
      .then(normalizeSnapshot)
      .then((next) => {
        if (req !== refreshRequest.current) return;
        if (!before) {
          adoptSettings(next);
          return;
        }
        setSnapshot(next);
        snapshotRef.current = next;
        const beforeActivation = toTriState(before.activationOverride);
        const beforeUi = toTriState(before.settingsUiOverride);
        const beforeMax = String(before.maxActiveDevices);
        setActivationMode((cur) => cur === beforeActivation ? toTriState(next.settings.activationOverride) : cur);
        setSettingsUiMode((cur) => cur === beforeUi ? toTriState(next.settings.settingsUiOverride) : cur);
        setRequireV2((cur) => cur === before.requireV2 ? next.settings.requireV2 : cur);
        setMaxActiveDevices((cur) => cur === beforeMax ? String(next.settings.maxActiveDevices) : cur);
        conflictBaseline.current = null;
      })
      .catch((err) => {
        if (req === refreshRequest.current) setLoadError(err ?? true);
      })
      .finally(() => {
        if (req === refreshRequest.current) setRefreshing(false);
      });
  }, [adoptSettings]);

  const loadConversations = useCallback((page: number) => {
    const req = ++convRequest.current;
    const queryKey = `${convState}|${convVersion}|${debouncedConvSearch}`;
    setConvLoading(true);
    setConvError(null);
    const version = convVersion === '' ? undefined : (Number(convVersion) as 1 | 2);
    api<unknown>(e2eeConversationsPath({
      page,
      size: PAGE_SIZE,
      state: convState,
      version,
      q: debouncedConvSearch || undefined,
    }))
      .then((res) => expectPage<E2eeConversationSummary>(res, 'e2ee conversations'))
      .then((data) => {
        if (req !== convRequest.current) return;
        setConversations(data);
        loadedConvPage.current = page;
        loadedConvQuery.current = queryKey;
        if (data.items.length === 0 && page > 0) {
          const lastPage = Math.max(0, Math.ceil(data.total / PAGE_SIZE) - 1);
          loadedConvPage.current = lastPage;
          updateUrl({ convPage: String(lastPage) }, { replace: true });
        }
      })
      .catch((err) => {
        if (req !== convRequest.current) return;
        setConvError(err ?? true);
        // A failed page turn must not leave the pager requesting the same
        // failed page forever ("Next" would become a no-op). Snap back to the
        // page whose rows are still on screen — but only for the same filter
        // query; a failed new filter must stay on its own (reset) page.
        if (queryKey === loadedConvQuery.current && page !== loadedConvPage.current) {
          updateUrl({ convPage: String(loadedConvPage.current) }, { replace: true });
        }
      })
      .finally(() => {
        if (req === convRequest.current) setConvLoading(false);
      });
  }, [convState, convVersion, debouncedConvSearch, updateUrl]);

  const loadDevices = useCallback((page: number) => {
    const req = ++deviceRequest.current;
    const queryKey = `${deviceStatus}|${deviceV2}|${debouncedDeviceUserId}|${debouncedDeviceId}|${debouncedDeviceSearch}`;
    if (deviceUserIdInvalid || deviceIdInvalid) {
      setDeviceLoading(false);
      setDeviceError(null);
      loadedDevicePage.current = 0;
      loadedDeviceQuery.current = '';
      if (url.devPage !== '0') updateUrl({ devPage: '0' }, { replace: true });
      return;
    }
    setDeviceLoading(true);
    setDeviceError(null);
    const supportsV2 = deviceV2 === '' ? undefined : deviceV2 === 'true';
    api<unknown>(e2eeDevicesPath({
      page,
      size: PAGE_SIZE,
      status: deviceStatus,
      supportsV2,
      userId: debouncedDeviceUserId || undefined,
      deviceId: debouncedDeviceId || undefined,
      q: debouncedDeviceSearch || undefined,
    }))
      .then((res) => expectPage<E2eeDeviceRosterEntry>(res, 'e2ee devices'))
      .then((data) => {
        if (req !== deviceRequest.current) return;
        setDevices(data);
        loadedDevicePage.current = page;
        loadedDeviceQuery.current = queryKey;
        if (data.items.length === 0 && page > 0) {
          const lastPage = Math.max(0, Math.ceil(data.total / PAGE_SIZE) - 1);
          loadedDevicePage.current = lastPage;
          updateUrl({ devPage: String(lastPage) }, { replace: true });
        }
      })
      .catch((err) => {
        if (req !== deviceRequest.current) return;
        setDeviceError(err ?? true);
        if (queryKey === loadedDeviceQuery.current && page !== loadedDevicePage.current) {
          updateUrl({ devPage: String(loadedDevicePage.current) }, { replace: true });
        }
      })
      .finally(() => {
        if (req === deviceRequest.current) setDeviceLoading(false);
      });
  }, [
    deviceStatus,
    deviceV2,
    debouncedDeviceUserId,
    deviceUserIdInvalid,
    debouncedDeviceId,
    deviceIdInvalid,
    debouncedDeviceSearch,
    updateUrl,
    url.devPage,
  ]);

  const loadOverCap = useCallback((page: number) => {
    const req = ++overRequest.current;
    const queryKey = debouncedOverSearch;
    setOverLoading(true);
    setOverError(null);
    api<unknown>(e2eeOverCapPath({
      page,
      size: PAGE_SIZE,
      q: debouncedOverSearch || undefined,
    }))
      .then((res) => normalizeOverCap(res, snapshotRef.current?.settings.maxActiveDevices ?? 10))
      .then((data) => {
        if (req !== overRequest.current) return;
        setOverCap(data);
        loadedOverPage.current = page;
        loadedOverQuery.current = queryKey;
        if (data.items.length === 0 && page > 0) {
          const lastPage = Math.max(0, Math.ceil(data.total / PAGE_SIZE) - 1);
          loadedOverPage.current = lastPage;
          updateUrl({ overPage: String(lastPage) }, { replace: true });
        }
      })
      .catch((err) => {
        if (req !== overRequest.current) return;
        setOverError(err ?? true);
        if (queryKey === loadedOverQuery.current && page !== loadedOverPage.current) {
          updateUrl({ overPage: String(loadedOverPage.current) }, { replace: true });
        }
      })
      .finally(() => {
        if (req === overRequest.current) setOverLoading(false);
      });
  }, [debouncedOverSearch, updateUrl]);

  const loadHistory = useCallback((page: number) => {
    const req = ++historyRequest.current;
    setHistoryLoading(true);
    setHistoryError(null);
    api<unknown>(e2eePolicyHistoryPath({ page, size: PAGE_SIZE }))
      .then((res) => expectPage<E2eePolicyHistoryEntry>(res, 'e2ee policy history'))
      .then((data) => {
        if (req !== historyRequest.current) return;
        setHistory(data);
        loadedHistPage.current = page;
        if (data.items.length === 0 && page > 0) {
          const lastPage = Math.max(0, Math.ceil(data.total / PAGE_SIZE) - 1);
          loadedHistPage.current = lastPage;
          updateUrl({ histPage: String(lastPage) }, { replace: true });
        }
      })
      .catch((err) => {
        if (req !== historyRequest.current) return;
        setHistoryError(err ?? true);
        if (page !== loadedHistPage.current) {
          updateUrl({ histPage: String(loadedHistPage.current) }, { replace: true });
        }
      })
      .finally(() => {
        if (req === historyRequest.current) setHistoryLoading(false);
      });
  }, [updateUrl]);

  const loadConversationDetail = useCallback((conversationId: string) => {
    const req = ++detailRequest.current;
    setConvDetail(null);
    setConvDetailError(null);
    setConvDetailLoading(true);
    api<unknown>(e2eeConversationDetailPath(conversationId), { noStore: true })
      .then(normalizeConversationDetail)
      .then((data) => {
        if (req !== detailRequest.current) return;
        setConvDetail(data);
      })
      .catch((err) => {
        if (req !== detailRequest.current) return;
        setConvDetailError(err ?? true);
      })
      .finally(() => {
        if (req === detailRequest.current) setConvDetailLoading(false);
      });
  }, []);

  useEffect(() => {
    conflictBaseline.current = null;
    snapshotRef.current = null;
    loadedConvPage.current = 0;
    loadedDevicePage.current = 0;
    loadedOverPage.current = 0;
    loadedHistPage.current = 0;
    if (!sessionLoading && isAdmin) {
      loadSnapshot();
    }
    return () => {
      refreshRequest.current += 1;
    };
  }, [sessionLoading, isAdmin, loadSnapshot]);

  useEffect(() => {
    if (!sessionLoading && isAdmin) {
      loadConversations(convPage);
    }
    return () => {
      convRequest.current += 1;
    };
  }, [sessionLoading, isAdmin, convPage, loadConversations]);

  useEffect(() => {
    if (!sessionLoading && isAdmin) {
      loadDevices(devicePage);
    }
    return () => {
      deviceRequest.current += 1;
    };
  }, [sessionLoading, isAdmin, devicePage, loadDevices]);

  useEffect(() => {
    if (!sessionLoading && isAdmin) {
      loadOverCap(overPage);
    }
    return () => {
      overRequest.current += 1;
    };
  }, [sessionLoading, isAdmin, overPage, loadOverCap]);

  useEffect(() => {
    if (!sessionLoading && isAdmin) {
      loadHistory(histPage);
    }
    return () => {
      historyRequest.current += 1;
    };
  }, [sessionLoading, isAdmin, histPage, loadHistory]);

  const convDetailId = url.convDetail.trim();
  useEffect(() => {
    if (!sessionLoading && isAdmin && convDetailId) {
      loadConversationDetail(convDetailId);
    } else {
      detailRequest.current += 1;
      setConvDetail(null);
      setConvDetailError(null);
      setConvDetailLoading(false);
    }
    return () => {
      detailRequest.current += 1;
    };
  }, [sessionLoading, isAdmin, convDetailId, loadConversationDetail]);

  const hasUnsavedPolicy = snapshot
    ? (activationMode !== toTriState(snapshot.settings.activationOverride)
      || settingsUiMode !== toTriState(snapshot.settings.settingsUiOverride)
      || requireV2 !== snapshot.settings.requireV2
      || Number(maxActiveDevices) !== snapshot.settings.maxActiveDevices)
    : false;
  useUnsavedChangesWarning(hasUnsavedPolicy);

  if (sessionLoading) return <Loading />;
  if (!isAdmin) {
    return (
      <div className="empty" role="status">
        <div className="state-icon" aria-hidden="true">!</div>
        <p className="state-title">{t('e2ee.adminOnly.title')}</p>
        <p className="state-hint">{t('e2ee.adminOnly.hint')}</p>
      </div>
    );
  }
  if (loadError !== null && !snapshot) return <ErrorBlock onRetry={loadSnapshot} error={loadError} />;
  if (!snapshot) return <Loading />;

  const parsedMax = Number(maxActiveDevices);
  const maxValid = Number.isInteger(parsedMax) && parsedMax >= 1 && parsedMax <= 20;
  const s = snapshot.settings;
  const o = snapshot.overview;
  // Older API snapshots predate overCapUsers; treat the missing field as zero
  // instead of crashing fmtNum(undefined) on a cached/stale bundle.
  const overCapUsers = o.overCapUsers ?? 0;
  const v2Share = o.activeDevices > 0 ? Math.round((o.v2CapableDevices / o.activeDevices) * 100) : 0;
  const dirty = activationMode !== toTriState(s.activationOverride)
    || settingsUiMode !== toTriState(s.settingsUiOverride)
    || requireV2 !== s.requireV2
    || parsedMax !== s.maxActiveDevices;
  const controlsBusy = refreshing || busy;

  const activationLabel = (mode: TriState) =>
    mode === 'on'
      ? t('e2ee.policy.activation.on')
      : mode === 'off'
        ? t('e2ee.policy.activation.off')
        : t('e2ee.policy.activation.inherit');

  const uiLabel = (mode: TriState) =>
    mode === 'on'
      ? t('e2ee.policy.settingsUi.show')
      : mode === 'off'
        ? t('e2ee.policy.settingsUi.hide')
        : t('e2ee.policy.settingsUi.inherit');

  const savePolicy = async (reason: string) => {
    if (!maxValid) return;
    setBusy(true);
    setActionError(null);
    const before = s;
    try {
      const updated = normalizeSnapshot(await api<unknown>('/api/v1/admin/e2ee/settings', {
        method: 'PATCH',
        body: {
          expectedRevision: s.revision,
          activationEnabled: fromTriState(activationMode),
          requireV2,
          settingsUiEnabled: fromTriState(settingsUiMode),
          maxActiveDevices: parsedMax,
          reason,
        },
      }));
      adoptSettings(updated);
      setConflict(false);
      setConfirmSave(false);
      toast.show(t('e2ee.policy.saved'));
      // Provenance changed: refresh history and over-cap counts against the new limit.
      if (histPage !== 0) updateUrl({ histPage: '0' }, { replace: true });
      else loadHistory(0);
      loadOverCap(overPage);
    } catch (err) {
      setConfirmSave(false);
      if (err instanceof ApiException && err.code === 'E2EE_SETTINGS_CONFLICT') {
        conflictBaseline.current = before;
        setConflict(true);
        loadSnapshot();
      } else {
        setActionError(err);
      }
    } finally {
      setBusy(false);
    }
  };

  const disableConversation = async (reason: string) => {
    if (!disableTarget) return;
    setBusy(true);
    setActionError(null);
    try {
      await api(e2eeConversationDisablePath(disableTarget.conversationId), {
        method: 'POST',
        body: { reason },
      });
      setDisableTarget(null);
      toast.show(t('e2ee.conversations.disabled'));
      loadSnapshot();
      loadConversations(convPage);
      if (convDetailId === disableTarget.conversationId) loadConversationDetail(convDetailId);
    } catch (err) {
      setActionError(err);
      setDisableTarget(null);
    } finally {
      setBusy(false);
    }
  };

  const revokeDevice = async (reason: string) => {
    if (!revokeDeviceTarget) return;
    const targetId = revokeDeviceTarget.id;
    setBusy(true);
    setActionError(null);
    try {
      await api(e2eeDeviceRevokePath(targetId), {
        method: 'POST',
        body: { reason },
      });
      setRevokeDeviceTarget(null);
      toast.show(t('e2ee.devices.revokedSuccess'));
      loadSnapshot();
      loadDevices(devicePage);
      loadOverCap(overPage);
      if (convDetailId) loadConversationDetail(convDetailId);
    } catch (err) {
      setActionError(err);
      setRevokeDeviceTarget(null);
      if (err instanceof ApiException && (err.status === 404 || err.status === 409)) {
        loadDevices(devicePage);
        loadOverCap(overPage);
      }
    } finally {
      setBusy(false);
    }
  };

  const revokeAllDevices = async (reason: string) => {
    if (!revokeAllTarget) return;
    const userId = revokeAllTarget.userId;
    setBusy(true);
    setActionError(null);
    try {
      const res = await api<unknown>(e2eeUserRevokeAllPath(userId), {
        method: 'POST',
        body: { reason },
      });
      const result = normalizeRevokeAll(res);
      setRevokeAllTarget(null);
      toast.show(t('e2ee.overCap.revokedAll', { count: result.revokedCount }));
      loadSnapshot();
      loadDevices(devicePage);
      loadOverCap(overPage);
      if (convDetailId) loadConversationDetail(convDetailId);
    } catch (err) {
      setActionError(err);
      setRevokeAllTarget(null);
      if (err instanceof ApiException && (err.status === 404 || err.status === 409)) {
        loadOverCap(overPage);
      }
    } finally {
      setBusy(false);
    }
  };

  const totalPages = conversations ? Math.max(1, Math.ceil(conversations.total / PAGE_SIZE)) : 1;
  const deviceTotalPages = devices ? Math.max(1, Math.ceil(devices.total / PAGE_SIZE)) : 1;
  const overTotalPages = overCap ? Math.max(1, Math.ceil(overCap.total / PAGE_SIZE)) : 1;
  const historyTotalPages = history ? Math.max(1, Math.ceil(history.total / PAGE_SIZE)) : 1;
  const hasConvFilters = convState !== 'ENABLED' || convVersion !== '' || debouncedConvSearch !== '';

  const summarizePolicyState = (state: Record<string, unknown> | null): string => {
    if (!state) return '—';
    const activation = state.activationEnabled === true
      ? t('e2ee.history.activationOn')
      : state.activationEnabled === false
        ? t('e2ee.history.activationOff')
        : '—';
    const v2 = state.requireV2 === true ? t('common.on') : state.requireV2 === false ? t('common.off') : '—';
    const ui = state.settingsUiOverride === true
      ? t('common.on')
      : state.settingsUiOverride === false
        ? t('common.off')
        : t('e2ee.history.inherit');
    const max = typeof state.maxActiveDevices === 'number' ? state.maxActiveDevices : '—';
    return t('e2ee.history.summary', { activation, v2, ui, max });
  };

  return (
    <>
      <div className="social-stack" aria-busy={refreshing}>
        <div className="social-banner is-info" role="note">
          <strong>{t('e2ee.privacy.title')}</strong>
          <div style={{ marginTop: 4 }}>{t('e2ee.privacy.body')}</div>
        </div>

        <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 12, flexWrap: 'wrap' }}>
          <Link to="/audit?action=E2EE_SETTINGS_UPDATE" className="btn ghost sm">
            {t('e2ee.policy.viewAudit')}
          </Link>
          <button
            type="button"
            className="btn ghost sm"
            onClick={() => {
              loadSnapshot();
              loadConversations(convPage);
              loadDevices(devicePage);
              loadOverCap(overPage);
              loadHistory(histPage);
            }}
            disabled={controlsBusy || convLoading || deviceLoading || overLoading || historyLoading}
          >
            {t('common.refresh')}
          </button>
        </div>

        {loadError !== null && (
          <div className="social-banner is-error" role="alert">
            <span>{formatError(loadError)}</span>{' '}
            <button type="button" className="btn ghost sm" onClick={loadSnapshot} disabled={controlsBusy}>
              {t('common.retry')}
            </button>
          </div>
        )}
        {conflict && !refreshing && (
          <div className="social-banner is-warn" role="alert">
            {t('e2ee.conflict')}
          </div>
        )}
        {actionError !== null && (
          <div className="social-banner is-error" role="alert">
            {formatError(actionError)}
          </div>
        )}

        <div className="kpi-grid">
          <div className="card kpi">
            <div className="label">{t('e2ee.kpi.activeDevices')}</div>
            <div className="value">{fmtNum(o.activeDevices)}</div>
          </div>
          <div className="card kpi">
            <div className="label">{t('e2ee.kpi.v2Devices')}</div>
            <div className="value">{fmtNum(o.v2CapableDevices)}</div>
            <div className="sub">{t('e2ee.kpi.v2Share', { pct: v2Share })}</div>
          </div>
          <div className="card kpi">
            <div className="label">{t('e2ee.kpi.usersWithDevices')}</div>
            <div className="value">{fmtNum(o.usersWithActiveDevice)}</div>
          </div>
          <div className="card kpi">
            <div className="label">{t('e2ee.kpi.enabledConversations')}</div>
            <div className="value">{fmtNum(o.enabledConversations)}</div>
            <div className="sub">{t('e2ee.kpi.split', { v2: fmtNum(o.v2Conversations), v1: fmtNum(o.v1Conversations) })}</div>
          </div>
          <div className="card kpi">
            <div className="label">{t('e2ee.kpi.revokedDevices')}</div>
            <div className="value">{fmtNum(o.revokedDevices)}</div>
          </div>
        </div>

        <section className="card" aria-labelledby="e2ee-policy-title">
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
            <h2 id="e2ee-policy-title">{t('e2ee.policy.title')}</h2>
            <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
              <Chip tone={overCapUsers > 0 ? 'high' : undefined}>
                {t('e2ee.policy.overCapChip', { count: fmtNum(overCapUsers) })}
              </Chip>
              <Chip>{t('e2ee.policy.revision', { rev: s.revision })}</Chip>
            </div>
          </div>
          <p className="page-blurb">{t('e2ee.policy.blurb')}</p>
          {overCapUsers > 0 && (
            <div className="social-banner is-warn" role="status">
              {t('e2ee.policy.overCapNotice', { count: fmtNum(overCapUsers), max: s.maxActiveDevices })}
            </div>
          )}

          <div style={{ display: 'grid', gap: 14, maxWidth: 640 }}>
            <label className="field">
              <span>
                {t('e2ee.policy.activation')}{' '}
                <Chip tone={s.activationEnabled ? 'success' : undefined}>
                  {t('e2ee.policy.effective', { state: s.activationEnabled ? t('common.on') : t('common.off') })}
                </Chip>
              </span>
              <select
                className="select"
                aria-label={t('e2ee.policy.activation')}
                value={activationMode}
                disabled={controlsBusy}
                onChange={(e) => setActivationMode(e.target.value as TriState)}
              >
                <option value="inherit">{t('e2ee.policy.activation.inherit')}</option>
                <option value="on">{t('e2ee.policy.activation.on')}</option>
                <option value="off">{t('e2ee.policy.activation.off')}</option>
              </select>
              <span className="muted meta-copy">
                {t('e2ee.policy.activation.inheritDetail', { state: s.envActivationDefault ? t('common.on') : t('common.off') })}
              </span>
            </label>

            <label className="field">
              <span>
                {t('e2ee.policy.settingsUi')}{' '}
                <Chip tone={s.settingsUiEnabled ? 'success' : undefined}>
                  {t('e2ee.policy.effective', { state: s.settingsUiEnabled ? t('common.on') : t('common.off') })}
                </Chip>
              </span>
              <select
                className="select"
                aria-label={t('e2ee.policy.settingsUi')}
                value={settingsUiMode}
                disabled={controlsBusy}
                onChange={(e) => setSettingsUiMode(e.target.value as TriState)}
              >
                <option value="inherit">{t('e2ee.policy.settingsUi.inherit')}</option>
                <option value="on">{t('e2ee.policy.settingsUi.show')}</option>
                <option value="off">{t('e2ee.policy.settingsUi.hide')}</option>
              </select>
            </label>

            <label className="check-row">
              <input
                type="checkbox"
                checked={requireV2}
                disabled={controlsBusy}
                onChange={(e) => setRequireV2(e.target.checked)}
              />
              <span>
                {t('e2ee.policy.requireV2')}{' '}
                <Chip tone={s.requireV2 ? 'success' : undefined}>
                  {s.requireV2 ? t('common.on') : t('common.off')}
                </Chip>
                <span className="state-hint social-flag-hint">{t('e2ee.policy.requireV2Hint')}</span>
              </span>
            </label>

            <label className="field" style={{ maxWidth: 260 }}>
              <span>{t('e2ee.policy.maxDevices')}</span>
              <input
                type="number"
                min={1}
                max={20}
                step={1}
                className="input"
                aria-label={t('e2ee.policy.maxDevices')}
                aria-invalid={!maxValid || undefined}
                aria-describedby={!maxValid ? 'e2ee-max-devices-error' : undefined}
                value={maxActiveDevices}
                disabled={controlsBusy}
                onChange={(e) => setMaxActiveDevices(e.target.value)}
              />
              {!maxValid ? (
                <span id="e2ee-max-devices-error" className="form-error" role="alert">
                  {t('e2ee.policy.maxDevicesHint')}
                </span>
              ) : (
                <span className="muted meta-copy">{t('e2ee.policy.maxDevicesHint')}</span>
              )}
            </label>
          </div>

          {s.updatedAt && (
            <p className="muted meta-copy" style={{ marginTop: 12 }}>
              {t('e2ee.policy.updatedBy', { time: fmtTime(s.updatedAt), actor: s.updatedBy ?? '—' })}
            </p>
          )}
          {s.updatedReason && (
            <p className="muted meta-copy" style={{ marginTop: 4 }}>
              {t('e2ee.policy.updatedReason', { reason: s.updatedReason })}
            </p>
          )}

          <button
            type="button"
            className="btn primary"
            disabled={!dirty || !maxValid || controlsBusy}
            onClick={() => setConfirmSave(true)}
          >
            {t('e2ee.policy.save')}
          </button>
        </section>

        <section className="card" aria-labelledby="e2ee-convs-title">
          <h2 id="e2ee-convs-title">{t('e2ee.conversations.title')}</h2>
          <p className="page-blurb">{t('e2ee.conversations.blurb')}</p>
          <div className="filters">
            <label className="filter-field">
              <span>{t('e2ee.conversations.filter.state')}</span>
              <select
                className="select"
                aria-label={t('e2ee.conversations.filter.state')}
                value={convState}
                onChange={(e) => updateUrl({ convState: e.target.value, convPage: '0' })}
              >
                <option value="ENABLED">{t('e2ee.conversations.filter.state.enabled')}</option>
                <option value="DISABLED">{t('e2ee.conversations.filter.state.disabled')}</option>
                <option value="ALL">{t('e2ee.conversations.filter.state.all')}</option>
              </select>
            </label>
            <label className="filter-field">
              <span>{t('e2ee.conversations.filter.version')}</span>
              <select
                className="select"
                aria-label={t('e2ee.conversations.filter.version')}
                value={convVersion}
                onChange={(e) => updateUrl({ convVersion: e.target.value, convPage: '0' })}
              >
                <option value="">{t('e2ee.conversations.filter.version.all')}</option>
                <option value="2">{t('e2ee.conversations.filter.version.v2')}</option>
                <option value="1">{t('e2ee.conversations.filter.version.v1')}</option>
              </select>
            </label>
            <label className="filter-field">
              <span>{t('e2ee.conversations.filter.search')}</span>
              <input
                className="input"
                aria-label={t('e2ee.conversations.filter.search')}
                placeholder={t('e2ee.conversations.filter.searchPlaceholder')}
                maxLength={100}
                value={convSearch}
                onChange={(e) => setConvSearch(e.target.value)}
              />
            </label>
          </div>
          {convError !== null && conversations && (
            <div className="form-error" role="alert">
              <span>{formatError(convError)}</span>{' '}
              <button
                type="button"
                className="btn ghost sm"
                onClick={() => loadConversations(convPage)}
                disabled={convLoading}
              >
                {t('common.retry')}
              </button>
            </div>
          )}
          {convError !== null && !conversations ? (
            <ErrorBlock error={convError} onRetry={() => loadConversations(convPage)} retrying={convLoading} />
          ) : !conversations ? (
            <Loading />
          ) : conversations.items.length === 0 ? (
            <Empty
              title={t(hasConvFilters ? 'e2ee.conversations.emptyFiltered' : 'e2ee.conversations.empty')}
              hint={hasConvFilters ? t('common.empty.filtered') : t('e2ee.conversations.blurb')}
              onClearFilters={hasConvFilters ? () => {
                convSearchDraft.reset('');
                updateUrl({ convState: 'ENABLED', convVersion: '', convQ: '', convPage: '0' });
              } : undefined}
            />
          ) : (
            <>
              <div className="table-wrap responsive-cards e2ee-table" aria-busy={convLoading || undefined}>
                <table>
                  <thead>
                    <tr>
                      <th scope="col">{t('e2ee.conversations.col.conversation')}</th>
                      <th scope="col">{t('e2ee.conversations.col.members')}</th>
                      <th scope="col">{t('e2ee.conversations.col.status')}</th>
                      <th scope="col">{t('e2ee.conversations.col.protocol')}</th>
                      <th scope="col" className="col-lo">{t('e2ee.conversations.col.messages')}</th>
                      <th scope="col" className="col-lo col-opt">{t('e2ee.conversations.col.createdAt')}</th>
                      <th scope="col" className="col-lo col-opt">{t('e2ee.conversations.col.lastMessage')}</th>
                      <th scope="col" className="col-actions">{t('common.actions')}</th>
                    </tr>
                  </thead>
                  <tbody>
                    {conversations.items.map((conv) => (
                      <tr className="plain" key={conv.conversationId}>
                        <td data-label={t('e2ee.conversations.col.conversation')} className="mono micro-copy">
                          {conv.conversationId}
                        </td>
                        <td data-label={t('e2ee.conversations.col.members')}>
                          {conv.members.map((m) => m.displayName || m.id.slice(0, 8)).join(' · ') || '—'}
                        </td>
                        <td data-label={t('e2ee.conversations.col.status')}>
                          <Chip tone={conv.e2eeEnabled ? 'success' : 'low'}>
                            {t(conv.e2eeEnabled ? 'e2ee.conversations.status.enabled' : 'e2ee.conversations.status.disabled')}
                          </Chip>
                        </td>
                        <td data-label={t('e2ee.conversations.col.protocol')}>
                          <Chip tone={conv.e2eeVersion === 2 ? 'success' : 'medium'}>
                            {t(conv.e2eeVersion === 2 ? 'e2ee.conversations.v2' : 'e2ee.conversations.v1')}
                          </Chip>
                        </td>
                        <td data-label={t('e2ee.conversations.col.messages')} className="col-lo">
                          {fmtNum(conv.encryptedMessageCount)}
                        </td>
                        <td data-label={t('e2ee.conversations.col.createdAt')} className="col-time col-lo col-opt">
                          {fmtTime(conv.createdAt)}
                        </td>
                        <td data-label={t('e2ee.conversations.col.lastMessage')} className="col-time col-lo col-opt">
                          {fmtTime(conv.lastMessageAt ?? conv.createdAt)}
                        </td>
                        <td data-label={t('common.actions')} className="col-actions">
                          <div className="action-row">
                            <button
                              type="button"
                              className="btn ghost sm"
                              aria-label={`${t('e2ee.detail.open')} · ${conv.conversationId}`}
                              onClick={() => updateUrl({ convDetail: conv.conversationId })}
                            >
                              {t('e2ee.detail.open')}
                            </button>
                            {conv.e2eeEnabled ? (
                              <button
                                type="button"
                                className="btn danger sm"
                                disabled={controlsBusy}
                                aria-label={`${t('e2ee.conversations.disable')} · ${conv.conversationId}`}
                                onClick={() => setDisableTarget(conv)}
                              >
                                {t('e2ee.conversations.disable')}
                              </button>
                            ) : (
                              <span className="muted">—</span>
                            )}
                          </div>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
              <Pager page={conversations.page} totalPages={totalPages} onPage={setConvPage} />
            </>
          )}
        </section>

        <section className="card" aria-labelledby="e2ee-roster-title">
          <h2 id="e2ee-roster-title">{t('e2ee.roster.title')}</h2>
          <p className="page-blurb">{t('e2ee.roster.blurb')}</p>
          <div className="filters">
            <label className="filter-field">
              <span>{t('e2ee.roster.filter.status')}</span>
              <select
                className="select"
                aria-label={t('e2ee.roster.filter.status')}
                value={deviceStatus}
                onChange={(e) => updateUrl({ devStatus: e.target.value, devPage: '0' })}
              >
                <option value="ACTIVE">{t('e2ee.devices.active')}</option>
                <option value="REVOKED">{t('e2ee.devices.revoked')}</option>
                <option value="ALL">{t('common.all')}</option>
              </select>
            </label>
            <label className="filter-field">
              <span>{t('e2ee.roster.filter.supportsV2')}</span>
              <select
                className="select"
                aria-label={t('e2ee.roster.filter.supportsV2')}
                value={deviceV2}
                onChange={(e) => updateUrl({ devV2: e.target.value, devPage: '0' })}
              >
                <option value="">{t('common.all')}</option>
                <option value="true">{t('e2ee.roster.filter.supportsV2.v2')}</option>
                <option value="false">{t('e2ee.roster.filter.supportsV2.v1')}</option>
              </select>
            </label>
            <label className="filter-field">
              <span>{t('e2ee.roster.filter.userId')}</span>
              <input
                className="input mono"
                aria-label={t('e2ee.roster.filter.userId')}
                aria-invalid={deviceUserIdInvalid || undefined}
                aria-describedby={deviceUserIdInvalid ? 'e2ee-roster-userid-error' : undefined}
                maxLength={36}
                placeholder="00000000-0000-0000-0000-000000000000"
                value={deviceUserId}
                onChange={(e) => setDeviceUserId(e.target.value)}
              />
              {deviceUserIdInvalid && (
                <span className="filter-field-hint" id="e2ee-roster-userid-error" role="alert">
                  {t('e2ee.roster.filter.userIdInvalid')}
                </span>
              )}
            </label>
            <label className="filter-field">
              <span>{t('e2ee.roster.filter.deviceId')}</span>
              <input
                className="input mono"
                aria-label={t('e2ee.roster.filter.deviceId')}
                aria-invalid={deviceIdInvalid || undefined}
                aria-describedby={deviceIdInvalid ? 'e2ee-roster-deviceid-error' : undefined}
                maxLength={36}
                placeholder="00000000-0000-0000-0000-000000000000"
                value={deviceIdInput}
                onChange={(e) => setDeviceIdInput(e.target.value)}
              />
              {deviceIdInvalid && (
                <span className="filter-field-hint" id="e2ee-roster-deviceid-error" role="alert">
                  {t('e2ee.roster.filter.deviceIdInvalid')}
                </span>
              )}
            </label>
            <label className="filter-field">
              <span>{t('e2ee.roster.filter.search')}</span>
              <input
                className="input"
                aria-label={t('e2ee.roster.filter.search')}
                placeholder={t('e2ee.roster.filter.searchPlaceholder')}
                maxLength={100}
                value={deviceSearch}
                onChange={(e) => setDeviceSearch(e.target.value)}
              />
            </label>
          </div>
          {deviceError !== null && devices && (
            <div className="form-error" role="alert">
              <span>{formatError(deviceError)}</span>{' '}
              <button
                type="button"
                className="btn ghost sm"
                onClick={() => loadDevices(devicePage)}
                disabled={deviceLoading}
              >
                {t('common.retry')}
              </button>
            </div>
          )}
          {deviceUserIdInvalid || deviceIdInvalid ? (
            <div className="empty">
              <div className="state-icon" aria-hidden="true">!</div>
              <p className="state-title">{t('e2ee.roster.invalidFilter.title')}</p>
              <p className="state-hint">{t('e2ee.roster.invalidFilter.hint')}</p>
              <button
                type="button"
                className="btn ghost"
                onClick={() => {
                  deviceUserDraft.reset('');
                  deviceIdDraft.reset('');
                  updateUrl({ devUser: '', devDevice: '', devPage: '0' }, { replace: true });
                }}
              >
                {t('e2ee.roster.invalidFilter.clear')}
              </button>
            </div>
          ) : deviceError !== null && !devices ? (
            <ErrorBlock error={deviceError} onRetry={() => loadDevices(devicePage)} retrying={deviceLoading} />
          ) : !devices ? (
            <Loading />
          ) : devices.items.length === 0 ? (
            <Empty
              title={t('e2ee.roster.empty')}
              hint={Boolean(url.devStatus !== 'ACTIVE' || url.devV2 || debouncedDeviceUserId || debouncedDeviceId || debouncedDeviceSearch) ? t('common.empty.filtered') : undefined}
              onClearFilters={Boolean(url.devStatus !== 'ACTIVE' || url.devV2 || debouncedDeviceUserId || debouncedDeviceId || debouncedDeviceSearch) ? () => {
                deviceUserDraft.reset('');
                deviceIdDraft.reset('');
                deviceSearchDraft.reset('');
                updateUrl({ devStatus: 'ACTIVE', devV2: '', devUser: '', devDevice: '', devQ: '', devPage: '0' });
              } : undefined}
            />
          ) : (
            <>
              <div className="table-wrap responsive-cards e2ee-table e2ee-roster-table" aria-busy={deviceLoading || undefined}>
                <table>
                  <thead>
                    <tr>
                      <th scope="col">{t('e2ee.roster.col.device')}</th>
                      <th scope="col">{t('e2ee.roster.col.user')}</th>
                      <th scope="col">{t('e2ee.roster.col.keys')}</th>
                      <th scope="col">{t('e2ee.roster.col.protocol')}</th>
                      <th scope="col">{t('e2ee.roster.col.status')}</th>
                      <th scope="col" className="col-lo">{t('e2ee.roster.col.createdAt')}</th>
                      <th scope="col" className="col-lo col-opt">{t('e2ee.roster.col.revokedAt')}</th>
                      <th scope="col" className="col-lo col-opt">{t('e2ee.roster.col.revokedBy')}</th>
                      <th scope="col" className="col-lo col-opt">{t('e2ee.roster.col.revokeReason')}</th>
                      <th scope="col" className="col-actions">{t('e2ee.roster.col.actions')}</th>
                    </tr>
                  </thead>
                  <tbody>
                    {devices.items.map((device) => (
                      <tr className="plain" key={device.id}>
                        <td data-label={t('e2ee.roster.col.device')} className="mono micro-copy">
                          {device.id}
                        </td>
                        <td data-label={t('e2ee.roster.col.user')}>
                          <Link className="row-link" to={`/users?userId=${encodeURIComponent(device.userId)}`}>
                            {device.userName || device.userId.slice(0, 8)}
                          </Link>
                          <div className="mono micro-copy muted">{device.userId}</div>
                        </td>
                        <td data-label={t('e2ee.roster.col.keys')} className="mono micro-copy">
                          <div>{device.fingerprint || '—'}</div>
                          {device.signingKeyFingerprint && (
                            <div className="muted">{device.signingKeyFingerprint}</div>
                          )}
                        </td>
                        <td data-label={t('e2ee.roster.col.protocol')}>
                          <Chip tone={device.supportsV2 ? 'success' : 'medium'}>
                            {t(device.supportsV2 ? 'e2ee.devices.v2' : 'e2ee.devices.v1')}
                          </Chip>
                        </td>
                        <td data-label={t('e2ee.roster.col.status')}>
                          <Chip tone={device.revokedAt ? 'low' : 'success'}>
                            {t(device.revokedAt ? 'e2ee.devices.revoked' : 'e2ee.devices.active')}
                          </Chip>
                        </td>
                        <td data-label={t('e2ee.roster.col.createdAt')} className="col-time col-lo">
                          {fmtTime(device.createdAt)}
                        </td>
                        <td data-label={t('e2ee.roster.col.revokedAt')} className="col-time col-lo col-opt">
                          {device.revokedAt ? fmtTime(device.revokedAt) : '—'}
                        </td>
                        <td data-label={t('e2ee.roster.col.revokedBy')} className="mono micro-copy col-lo col-opt">
                          {device.revokedAt
                            ? (device.revokedBy || t('e2ee.roster.revokedBySelf'))
                            : '—'}
                        </td>
                        <td data-label={t('e2ee.roster.col.revokeReason')} className="col-lo col-opt">
                          {device.revokeReason || '—'}
                        </td>
                        <td data-label={t('e2ee.roster.col.actions')} className="col-actions">
                          <button
                            type="button"
                            className="btn danger sm"
                            disabled={Boolean(device.revokedAt) || controlsBusy}
                            aria-label={`${t('e2ee.devices.revoke')} · ${device.id}`}
                            onClick={() => setRevokeDeviceTarget({
                              id: device.id,
                              fingerprint: device.fingerprint,
                              supportsV2: device.supportsV2,
                              userId: device.userId,
                              userName: device.userName,
                            })}
                          >
                            {t('e2ee.devices.revoke')}
                          </button>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
              <Pager page={devices.page} totalPages={deviceTotalPages} onPage={setDevicePage} />
            </>
          )}
        </section>

        <section className="card" aria-labelledby="e2ee-overcap-title">
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
            <h2 id="e2ee-overcap-title">{t('e2ee.overCap.title')}</h2>
            <div style={{ display: 'flex', gap: 6, flexWrap: 'wrap' }}>
              <Chip>{t('e2ee.overCap.policyMax', { max: overCap?.maxActiveDevices ?? s.maxActiveDevices })}</Chip>
              {overCap && <Chip tone={overCap.total > 0 ? 'high' : undefined}>{t('e2ee.overCap.total', { total: fmtNum(overCap.total) })}</Chip>}
            </div>
          </div>
          <p className="page-blurb">{t('e2ee.overCap.blurb', { max: overCap?.maxActiveDevices ?? s.maxActiveDevices })}</p>
          <div className="filters">
            <label className="filter-field">
              <span>{t('e2ee.overCap.filter.search')}</span>
              <input
                className="input"
                aria-label={t('e2ee.overCap.filter.search')}
                placeholder={t('e2ee.overCap.filter.searchPlaceholder')}
                maxLength={100}
                value={overSearch}
                onChange={(e) => setOverSearch(e.target.value)}
              />
            </label>
          </div>
          {overError !== null && overCap && (
            <div className="form-error" role="alert">
              <span>{formatError(overError)}</span>{' '}
              <button
                type="button"
                className="btn ghost sm"
                onClick={() => loadOverCap(overPage)}
                disabled={overLoading}
              >
                {t('common.retry')}
              </button>
            </div>
          )}
          {overError !== null && !overCap ? (
            <ErrorBlock error={overError} onRetry={() => loadOverCap(overPage)} retrying={overLoading} />
          ) : !overCap ? (
            <Loading />
          ) : overCap.items.length === 0 ? (
            <Empty
              title={t(debouncedOverSearch ? 'e2ee.overCap.emptyFiltered' : 'e2ee.overCap.empty')}
              hint={debouncedOverSearch ? t('common.empty.filtered') : undefined}
              onClearFilters={debouncedOverSearch ? () => {
                overSearchDraft.reset('');
                updateUrl({ overQ: '', overPage: '0' });
              } : undefined}
            />
          ) : (
            <>
              <div style={{ display: 'grid', gap: 12 }} aria-busy={overLoading || undefined}>
                {overCap.items.map((user) => (
                  <article
                    key={user.userId}
                    className="card"
                    style={{ padding: 12 }}
                    aria-label={user.userName || user.userId}
                  >
                    <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', gap: 8, flexWrap: 'wrap' }}>
                      <div>
                        <Link className="row-link" to={`/users?userId=${encodeURIComponent(user.userId)}`}>
                          {user.userName || user.userId.slice(0, 8)}
                        </Link>
                        <div className="mono micro-copy muted">{user.userId}</div>
                      </div>
                      <div className="action-row">
                        <Chip tone="high">
                          {t('e2ee.overCap.col.active')}: {fmtNum(user.activeDeviceCount)}
                        </Chip>
                        <Chip tone="high">{t('e2ee.overCap.col.overBy')}: +{fmtNum(user.overBy)}</Chip>
                        <button
                          type="button"
                          className="btn danger sm"
                          disabled={controlsBusy}
                          aria-label={`${t('e2ee.overCap.revokeAll')} · ${user.userId}`}
                          onClick={() => setRevokeAllTarget(user)}
                        >
                          {t('e2ee.overCap.revokeAll')}
                        </button>
                      </div>
                    </div>
                    <h3 style={{ fontSize: '0.875rem', margin: '10px 0 6px' }}>
                      {t('e2ee.overCap.devicesHeading')}
                    </h3>
                    <ul style={{ listStyle: 'none', padding: 0, margin: 0, display: 'grid', gap: 8 }}>
                      {user.devices.map((device) => (
                        <li
                          key={device.id}
                          style={{ display: 'flex', justifyContent: 'space-between', gap: 8, flexWrap: 'wrap', alignItems: 'center' }}
                        >
                          <div className="mono micro-copy" style={{ overflowWrap: 'anywhere' }}>
                            <div>{device.fingerprint || '—'}</div>
                            {device.signingKeyFingerprint && (
                              <div className="muted">{device.signingKeyFingerprint}</div>
                            )}
                            <div className="muted">
                              {device.id} · {fmtTime(device.createdAt)}
                            </div>
                          </div>
                          <div className="action-row">
                            <Chip tone={device.supportsV2 ? 'success' : 'medium'}>
                              {t(device.supportsV2 ? 'e2ee.devices.v2' : 'e2ee.devices.v1')}
                            </Chip>
                            <button
                              type="button"
                              className="btn danger sm"
                              disabled={controlsBusy}
                              aria-label={`${t('e2ee.devices.revoke')} · ${device.id}`}
                              onClick={() => setRevokeDeviceTarget({
                                id: device.id,
                                fingerprint: device.fingerprint,
                                supportsV2: device.supportsV2,
                                userId: user.userId,
                                userName: user.userName,
                              })}
                            >
                              {t('e2ee.devices.revoke')}
                            </button>
                          </div>
                        </li>
                      ))}
                    </ul>
                  </article>
                ))}
              </div>
              <Pager page={overCap.page} totalPages={overTotalPages} onPage={setOverPage} />
            </>
          )}
        </section>

        <section className="card" aria-labelledby="e2ee-history-title">
          <h2 id="e2ee-history-title">{t('e2ee.history.title')}</h2>
          <p className="page-blurb">{t('e2ee.history.blurb')}</p>
          {historyError !== null && history && (
            <div className="form-error" role="alert">
              <span>{formatError(historyError)}</span>{' '}
              <button
                type="button"
                className="btn ghost sm"
                onClick={() => loadHistory(histPage)}
                disabled={historyLoading}
              >
                {t('common.retry')}
              </button>
            </div>
          )}
          {historyError !== null && !history ? (
            <ErrorBlock error={historyError} onRetry={() => loadHistory(histPage)} retrying={historyLoading} />
          ) : !history ? (
            <Loading />
          ) : history.items.length === 0 ? (
            <Empty title={t('e2ee.history.empty')} />
          ) : (
            <>
              <div className="table-wrap responsive-cards e2ee-table" aria-busy={historyLoading || undefined}>
                <table>
                  <thead>
                    <tr>
                      <th scope="col">{t('e2ee.history.col.revision')}</th>
                      <th scope="col">{t('e2ee.history.col.actor')}</th>
                      <th scope="col">{t('e2ee.history.col.before')}</th>
                      <th scope="col">{t('e2ee.history.col.after')}</th>
                      <th scope="col">{t('e2ee.history.col.reason')}</th>
                      <th scope="col" className="col-lo">{t('e2ee.history.col.createdAt')}</th>
                    </tr>
                  </thead>
                  <tbody>
                    {history.items.map((entry) => (
                      <tr className="plain" key={entry.id}>
                        <td data-label={t('e2ee.history.col.revision')}>
                          <Chip>#{entry.revision}</Chip>
                        </td>
                        <td data-label={t('e2ee.history.col.actor')}>
                          <div>{entry.actorName || entry.actorId || '—'}</div>
                          {entry.actorRole && (
                            <Chip>{labelFromMap(ROLE_KEYS, entry.actorRole, t)}</Chip>
                          )}
                        </td>
                        <td
                          data-label={t('e2ee.history.col.before')}
                          className="meta-copy"
                          title={entry.before ? JSON.stringify(entry.before) : undefined}
                        >
                          {summarizePolicyState(entry.before)}
                        </td>
                        <td
                          data-label={t('e2ee.history.col.after')}
                          className="meta-copy"
                          title={entry.after ? JSON.stringify(entry.after) : undefined}
                        >
                          {summarizePolicyState(entry.after)}
                        </td>
                        <td data-label={t('e2ee.history.col.reason')}>{entry.reason || '—'}</td>
                        <td data-label={t('e2ee.history.col.createdAt')} className="col-time col-lo">
                          {fmtTime(entry.createdAt)}
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
              </div>
              <Pager page={history.page} totalPages={historyTotalPages} onPage={setHistPage} />
            </>
          )}
        </section>
      </div>

      {convDetailId && (
        <Drawer
          title={t('e2ee.detail.title')}
          sub={convDetailId}
          onClose={() => updateUrl({ convDetail: '' }, { replace: true })}
        >
          <p className="muted meta-copy">{t('e2ee.detail.privacy')}</p>
          {convDetailError !== null && convDetail !== null && (
            <div className="form-error" role="alert">
              <span>{formatError(convDetailError)}</span>{' '}
              <button
                type="button"
                className="btn ghost sm"
                onClick={() => loadConversationDetail(convDetailId)}
                disabled={convDetailLoading}
              >
                {t('common.retry')}
              </button>
            </div>
          )}
          {convDetailLoading && !convDetail ? (
            <Loading />
          ) : convDetailError !== null && !convDetail ? (
            <ErrorBlock
              error={convDetailError}
              onRetry={() => loadConversationDetail(convDetailId)}
              retrying={convDetailLoading}
            />
          ) : !convDetail ? (
            <Loading />
          ) : (
            <>
              <section>
                <h3>{t('e2ee.detail.overview')}</h3>
                <dl className="evidence-meta">
                  <div>
                    <dt>{t('e2ee.detail.type')}</dt>
                    <dd>
                      {convDetail.type === 'DIRECT'
                        ? t('e2ee.detail.type.DIRECT')
                        : convDetail.type === 'GROUP'
                          ? t('e2ee.detail.type.GROUP')
                          : (convDetail.type || '—')}
                    </dd>
                  </div>
                  <div>
                    <dt>{t('e2ee.detail.conversationTitle')}</dt>
                    <dd>{convDetail.title || '—'}</dd>
                  </div>
                  <div>
                    <dt>{t('e2ee.detail.status')}</dt>
                    <dd>
                      <Chip tone={convDetail.e2eeEnabled ? 'success' : 'low'}>
                        {t(convDetail.e2eeEnabled ? 'e2ee.conversations.status.enabled' : 'e2ee.conversations.status.disabled')}
                      </Chip>
                    </dd>
                  </div>
                  <div>
                    <dt>{t('e2ee.detail.version')}</dt>
                    <dd>
                      <Chip tone={convDetail.e2eeVersion === 2 ? 'success' : 'medium'}>
                        {t(convDetail.e2eeVersion === 2 ? 'e2ee.conversations.v2' : 'e2ee.conversations.v1')}
                      </Chip>
                    </dd>
                  </div>
                  <div>
                    <dt>{t('e2ee.detail.members')}</dt>
                    <dd>{fmtNum(convDetail.memberCount)}</dd>
                  </div>
                  <div>
                    <dt>{t('e2ee.detail.encryptedMessages')}</dt>
                    <dd>{fmtNum(convDetail.encryptedMessageCount)}</dd>
                  </div>
                  <div>
                    <dt>{t('e2ee.detail.createdAt')}</dt>
                    <dd>{fmtTime(convDetail.createdAt)}</dd>
                  </div>
                  <div>
                    <dt>{t('e2ee.detail.lastMessage')}</dt>
                    <dd>{fmtTime(convDetail.lastMessageAt)}</dd>
                  </div>
                </dl>
              </section>
              <section>
                <h3>{t('e2ee.detail.deviceSummary')}</h3>
                <p>
                  {t('e2ee.detail.deviceSummaryValue', {
                    active: fmtNum(convDetail.deviceSummary.activeDevices),
                    revoked: fmtNum(convDetail.deviceSummary.revokedDevices),
                    v2: fmtNum(convDetail.deviceSummary.v2CapableActiveDevices),
                  })}
                </p>
                <div className="action-row">
                  <Chip tone={convDetail.deviceSummary.allMembersHaveActiveDevice ? 'success' : 'high'}>
                    {t('e2ee.detail.allMembersHaveDevice', {
                      state: t(convDetail.deviceSummary.allMembersHaveActiveDevice ? 'common.yes' : 'common.no'),
                    })}
                  </Chip>
                  <Chip tone={convDetail.deviceSummary.allActiveDevicesSupportV2 ? 'success' : 'medium'}>
                    {t('e2ee.detail.allActiveV2', {
                      state: t(convDetail.deviceSummary.allActiveDevicesSupportV2 ? 'common.yes' : 'common.no'),
                    })}
                  </Chip>
                </div>
              </section>
              <section>
                <h3>{t('e2ee.detail.revocationSummary')}</h3>
                <p>
                  {t('e2ee.detail.revocationSummaryValue', {
                    revoked: convDetail.revocationSummary.revokedDevices,
                    active: convDetail.revocationSummary.activeDevices,
                    members: convDetail.revocationSummary.membersWithRevokedDevices,
                  })}
                </p>
                <p className="muted meta-copy">
                  {t('e2ee.detail.lastRevokedAt')}: {fmtTime(convDetail.revocationSummary.lastRevokedAt)}
                </p>
              </section>
              <section>
                <h3>{t('e2ee.detail.membersHeading')}</h3>
                <div style={{ display: 'grid', gap: 10 }}>
                  {convDetail.members.map((member) => (
                    <article key={member.userId} className="card" style={{ padding: 10 }}>
                      <div style={{ display: 'flex', justifyContent: 'space-between', gap: 8, flexWrap: 'wrap' }}>
                        <div>
                          <strong>{member.displayName || member.userId}</strong>
                          <div className="mono micro-copy muted">{member.userId}</div>
                        </div>
                        <Chip tone={member.hasActiveDevice ? 'success' : 'high'}>
                          {t('e2ee.detail.memberCounts', {
                            active: member.activeDeviceCount,
                            revoked: member.revokedDeviceCount,
                          })}
                        </Chip>
                      </div>
                      {member.devices.length === 0 ? (
                        <p className="muted meta-copy">{t('e2ee.detail.noDevices')}</p>
                      ) : (
                        <ul style={{ listStyle: 'none', padding: 0, margin: '8px 0 0', display: 'grid', gap: 6 }}>
                          {member.devices.map((device) => (
                            <li key={device.id} className="micro-copy" style={{ overflowWrap: 'anywhere' }}>
                              <div className="mono">{device.fingerprint || '—'}</div>
                              {device.signingKeyFingerprint && (
                                <div className="mono muted">{device.signingKeyFingerprint}</div>
                              )}
                              <div className="action-row" style={{ marginTop: 4 }}>
                                <Chip tone={device.supportsV2 ? 'success' : 'medium'}>
                                  {t(device.supportsV2 ? 'e2ee.devices.v2' : 'e2ee.devices.v1')}
                                </Chip>
                                <Chip tone={device.revokedAt ? 'low' : 'success'}>
                                  {t(device.revokedAt ? 'e2ee.devices.revoked' : 'e2ee.devices.active')}
                                </Chip>
                                <span className="muted">
                                  {device.revokedAt
                                    ? t('e2ee.detail.deviceRevoked', { time: fmtTime(device.revokedAt) })
                                    : fmtTime(device.createdAt)}
                                </span>
                              </div>
                              {device.revokeReason && (
                                <div className="muted">
                                  {t('e2ee.roster.col.revokeReason')}: <span>{device.revokeReason}</span>
                                </div>
                              )}
                            </li>
                          ))}
                        </ul>
                      )}
                    </article>
                  ))}
                </div>
              </section>
            </>
          )}
        </Drawer>
      )}

      {confirmSave && (
        <ConfirmDialog
          title={t('e2ee.policy.confirmTitle')}
          requireReason
          maxReasonLength={500}
          confirmDanger={activationMode === 'off'}
          busy={busy}
          onConfirm={(reason) => void savePolicy(reason)}
          onCancel={() => setConfirmSave(false)}
        >
          <p className="muted meta-copy">
            {t('e2ee.policy.confirmSummary', {
              activation: activationLabel(activationMode),
              v2: requireV2 ? t('common.on') : t('common.off'),
              ui: uiLabel(settingsUiMode),
              max: parsedMax,
            })}
          </p>
          <p className="muted meta-copy">{t('stepUp.required')}</p>
        </ConfirmDialog>
      )}

      {disableTarget && (
        <ConfirmDialog
          title={t('e2ee.conversations.confirmDisable')}
          requireReason
          maxReasonLength={500}
          confirmDanger
          busy={busy}
          onConfirm={(reason) => void disableConversation(reason)}
          onCancel={() => setDisableTarget(null)}
        >
          <p className="muted meta-copy">{t('e2ee.conversations.disableHint')}</p>
          <p className="mono micro-copy">{disableTarget.conversationId}</p>
        </ConfirmDialog>
      )}

      {revokeDeviceTarget && (
        <ConfirmDialog
          title={t('e2ee.roster.confirmRevoke')}
          requireReason
          maxReasonLength={500}
          confirmDanger
          busy={busy}
          onConfirm={(reason) => void revokeDevice(reason)}
          onCancel={() => setRevokeDeviceTarget(null)}
        >
          <p className="muted meta-copy">{t('e2ee.roster.revokeHint')}</p>
          <p className="mono micro-copy" style={{ overflowWrap: 'anywhere' }}>
            {revokeDeviceTarget.fingerprint || revokeDeviceTarget.id}
          </p>
          <p className="mono micro-copy muted">{revokeDeviceTarget.id}</p>
        </ConfirmDialog>
      )}

      {revokeAllTarget && (
        <ConfirmDialog
          title={t('e2ee.overCap.confirmRevokeAll')}
          requireReason
          maxReasonLength={500}
          confirmDanger
          busy={busy}
          onConfirm={(reason) => void revokeAllDevices(reason)}
          onCancel={() => setRevokeAllTarget(null)}
        >
          <p className="muted meta-copy">{t('e2ee.overCap.revokeAllHint')}</p>
          <p>
            {revokeAllTarget.userName || revokeAllTarget.userId}
          </p>
          <p className="mono micro-copy muted">{revokeAllTarget.userId}</p>
        </ConfirmDialog>
      )}

      <Toast message={toast.message} />
    </>
  );
}
