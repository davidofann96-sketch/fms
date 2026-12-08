import axios from 'axios'
import {
  computed,
  getCurrentScope,
  onScopeDispose,
  reactive,
  readonly,
  ref,
  shallowRef,
  watch
} from 'vue'
import {
  captureWecomConfigurationScope,
  getApiErrorMessage,
  getWecomConfig,
  isWecomConfigurationScopeCurrent,
  saveWecomConfig,
  testWecomConfig,
  type WecomConfig,
  type WecomConfigRequest
} from '../api/p1'
import { tenantQueryContext } from './tenant-query-context'

type ConfigurationScope = ReturnType<typeof captureWecomConfigurationScope>

function emptyDraft() {
  return {
    corpId: '',
    agentId: '',
    redirectUri: '',
    appSecret: '',
    enterpriseVerifyCode: '',
    enabled: false,
    autoSync: false,
    firstScanMode: 'auto_create' as WecomConfigRequest['firstScanMode'],
    verifyMode: null as WecomConfigRequest['verifyMode'] | null,
    jwtExpiresHours: 24 as WecomConfigRequest['jwtExpiresHours'],
    refreshExpiresDays: 90 as WecomConfigRequest['refreshExpiresDays'],
    idleTimeoutHours: 4 as WecomConfigRequest['idleTimeoutHours'],
    secretAction: 'KEEP' as WecomConfigRequest['secretAction'],
    verificationSecretAction: 'KEEP' as WecomConfigRequest['verificationSecretAction']
  }
}

// 页面失效标记只防止串页及旧输入被当成已测试，不能替代服务端当前授权和保存验证。
export function useWecomConfigurationForm(
  canConfigure: () => boolean,
  confirmDisable: () => Promise<boolean>
) {
  const draft = reactive(emptyDraft())
  const snapshot = shallowRef<WecomConfig | null>(null)
  const busy = ref<'read' | 'test' | 'confirm' | 'save' | null>(null)
  const error = ref('')
  const message = ref('')
  const needsReload = ref(false)
  const uncertainSave = ref(false)
  const uncertainReadGeneration = ref<number | null>(null)
  const testedAt = ref<number | null>(null)
  const inputGeneration = ref(0)
  let requestNumber = 0,
    disposed = false
  let snapshotScope: ConfigurationScope | null = null

  watch(
    draft,
    () => {
      inputGeneration.value++
      testedAt.value = null
      message.value = ''
    },
    { flush: 'sync' }
  )
  watch(
    () => draft.verifyMode,
    (mode) => {
      if (mode !== 'enterprise_code') {
        draft.enterpriseVerifyCode = ''
        draft.verificationSecretAction = 'KEEP'
      }
    },
    { flush: 'sync' }
  )
  watch(
    () => draft.secretAction,
    (action) => {
      if (action === 'KEEP') draft.appSecret = ''
    },
    { flush: 'sync' }
  )
  watch(
    () => draft.verificationSecretAction,
    (action) => {
      if (action === 'KEEP') draft.enterpriseVerifyCode = ''
    },
    { flush: 'sync' }
  )

  const tested = computed(() => testedAt.value !== null && testedAt.value === inputGeneration.value)
  const canTest = computed(
    () =>
      canConfigure() &&
      !tenantQueryContext.changing &&
      !busy.value &&
      !needsReload.value &&
      snapshot.value?.configRevision != null &&
      snapshotScope !== null &&
      isWecomConfigurationScopeCurrent(snapshotScope)
  )
  const newIntent = computed(
    () =>
      !uncertainSave.value ||
      (uncertainReadGeneration.value !== null &&
        inputGeneration.value > uncertainReadGeneration.value)
  )
  const canSave = computed(() => canTest.value && tested.value && newIntent.value)
  const active = (number: number, scope?: ConfigurationScope) =>
    !disposed && number === requestNumber && canConfigure() && !tenantQueryContext.changing &&
    (scope === undefined || isWecomConfigurationScopeCurrent(scope))

  function clearSecrets() {
    draft.appSecret = ''
    draft.enterpriseVerifyCode = ''
  }
  function reset() {
    requestNumber++
    snapshotScope = null
    snapshot.value = null
    busy.value = null
    needsReload.value = false
    uncertainSave.value = false
    uncertainReadGeneration.value = null
    Object.assign(draft, emptyDraft())
    testedAt.value = null
    error.value = ''
    message.value = ''
  }

  function adopt(data: WecomConfig, scope: ConfigurationScope) {
    if (
      !data ||
      (scope._tenantCode !== null && data.tenantCode !== scope._tenantCode) ||
      !['UNCONFIGURED', 'READY', 'SECRET_UNAVAILABLE', 'UNKNOWN'].includes(data.readiness) ||
      (data.configRevision !== null &&
        (typeof data.configRevision !== 'string' ||
          !/^[1-9][0-9]{0,18}$/.test(data.configRevision) ||
          BigInt(data.configRevision) > 9223372036854775807n))
    ) {
      throw new Error('配置响应无法核实')
    }
    snapshotScope = scope
    snapshot.value = {
      tenantCode: data.tenantCode,
      corpId: data.corpId,
      agentId: data.agentId,
      redirectUri: data.redirectUri,
      enabled: data.enabled,
      autoSync: data.autoSync,
      firstScanMode: data.firstScanMode,
      verifyMode: data.verifyMode,
      jwtExpiresHours: data.jwtExpiresHours,
      refreshExpiresDays: data.refreshExpiresDays,
      idleTimeoutHours: data.idleTimeoutHours,
      configured: data.configured,
      configRevision: data.configRevision,
      secretConfigured: data.secretConfigured,
      verificationSecretConfigured: data.verificationSecretConfigured,
      readiness: data.readiness
    }
    Object.assign(draft, {
      corpId: data.corpId ?? '',
      agentId: data.agentId ?? '',
      redirectUri: data.redirectUri ?? '',
      enabled: data.enabled,
      autoSync: data.autoSync,
      firstScanMode: data.firstScanMode,
      verifyMode: data.verifyMode,
      jwtExpiresHours: data.jwtExpiresHours,
      refreshExpiresDays: data.refreshExpiresDays,
      idleTimeoutHours: data.idleTimeoutHours,
      appSecret: '',
      enterpriseVerifyCode: '',
      secretAction: 'KEEP',
      verificationSecretAction: 'KEEP'
    })
    testedAt.value = null
    needsReload.value = false
    if (uncertainSave.value) uncertainReadGeneration.value = inputGeneration.value
  }

  function payload(): WecomConfigRequest | null {
    const revision = snapshot.value?.configRevision
    if (!revision) {
      error.value = '当前配置修订不可用，请重新读取。'
      return null
    }
    if (
      !draft.corpId.trim() ||
      !draft.agentId.trim() ||
      !draft.redirectUri.trim() ||
      !draft.verifyMode
    ) {
      error.value = '请填写企业标识、应用编号、回调地址并选择首次验证方式。'
      return null
    }
    if (
      (draft.secretAction === 'REPLACE' && !draft.appSecret.trim()) ||
      (draft.verificationSecretAction === 'REPLACE' && !draft.enterpriseVerifyCode.trim())
    ) {
      error.value = '选择替换后，请输入本次应用秘密或企业验证码。'
      return null
    }
    return {
      corpId: draft.corpId,
      agentId: draft.agentId,
      redirectUri: draft.redirectUri,
      appSecret: draft.secretAction === 'REPLACE' ? draft.appSecret : null,
      enterpriseVerifyCode:
        draft.verificationSecretAction === 'REPLACE' ? draft.enterpriseVerifyCode : null,
      enabled: draft.enabled,
      autoSync: draft.autoSync,
      firstScanMode: draft.firstScanMode,
      verifyMode: draft.verifyMode,
      jwtExpiresHours: draft.jwtExpiresHours,
      refreshExpiresDays: draft.refreshExpiresDays,
      idleTimeoutHours: draft.idleTimeoutHours,
      expectedConfigRevision: revision,
      secretAction: draft.secretAction,
      verificationSecretAction: draft.verificationSecretAction
    }
  }

  async function load() {
    if (disposed || !canConfigure() || tenantQueryContext.changing || busy.value) return
    const scope = captureWecomConfigurationScope()
    const number = ++requestNumber
    busy.value = 'read'
    needsReload.value = true
    testedAt.value = null
    error.value = ''
    message.value = ''
    clearSecrets()
    try {
      const data = await getWecomConfig(scope)
      if (active(number, scope)) adopt(data, scope)
    } catch (failure) {
      if (active(number, scope)) error.value = getApiErrorMessage(failure, '配置读取失败，请重新读取。')
    } finally {
      if (active(number, scope)) busy.value = null
    }
  }

  async function testConnection() {
    const scope = snapshotScope
    if (!canTest.value || !scope || !isWecomConfigurationScopeCurrent(scope)) return
    const input = payload()
    if (!input) return
    const number = ++requestNumber,
      generation = inputGeneration.value
    busy.value = 'test'
    testedAt.value = null
    error.value = ''
    message.value = ''
    try {
      const result = await testWecomConfig(input, scope)
      if (!active(number, scope)) return
      if (result.configRevision !== input.expectedConfigRevision) {
        needsReload.value = true
        throw new Error('配置修订已变化')
      }
      if (result.connected !== true || generation !== inputGeneration.value)
        throw new Error('测试未确认当前输入')
      testedAt.value = generation
      message.value = '当前配置测试通过，保存时仍会重新验证。'
    } catch (failure) {
      if (active(number, scope)) {
        error.value = getApiErrorMessage(failure, '测试未确认成功，请检查配置后重新测试。')
        clearSecrets()
      }
    } finally {
      if (active(number, scope)) busy.value = null
    }
  }

  async function save() {
    const scope = snapshotScope
    if (!canSave.value || !scope || !isWecomConfigurationScopeCurrent(scope)) return
    if (snapshot.value?.enabled === true && draft.enabled === false) {
      const number = ++requestNumber,
        generation = inputGeneration.value
      busy.value = 'confirm'
      try {
        const confirmed = await confirmDisable()
        if (!active(number, scope)) return
        busy.value = null
        if (!confirmed || generation !== inputGeneration.value || !canSave.value) return
      } catch {
        if (active(number, scope)) busy.value = null
        return
      }
    }
    const input = payload()
    if (!input) return
    const number = ++requestNumber,
      generation = inputGeneration.value
    busy.value = 'save'
    error.value = ''
    message.value = ''
    testedAt.value = null
    try {
      const result = await saveWecomConfig(input, scope)
      if (!active(number, scope)) return
      if (generation !== inputGeneration.value) {
        needsReload.value = true
        message.value = '配置已保存，当前输入已变化，请重新读取核实。'
      } else {
        adopt(result, scope)
        message.value = '配置已保存。'
      }
    } catch (failure) {
      if (!active(number, scope)) return
      const response = axios.isAxiosError(failure) ? failure.response : undefined
      const code: unknown = (response?.data as { code?: unknown } | undefined)?.code
      const statuses: Record<number, number> = {
        3001: 403,
        4001: 400,
        4002: 400,
        9001: 500,
        1093: 409,
        1094: 503,
        1095: 503
      }
      const known =
        typeof code === 'number' &&
        typeof response?.status === 'number' &&
        response.status === statuses[code]
      needsReload.value = !known || code === 1093 || code === 1095
      if (!known || code === 1095) {
        uncertainSave.value = true
        uncertainReadGeneration.value = null
      }
      const unknownMessage = '保存结果尚未确认，请重新读取核实；请勿重复保存。'
      error.value = known ? getApiErrorMessage(failure, unknownMessage) : unknownMessage
    } finally {
      if (active(number, scope)) {
        clearSecrets()
        busy.value = null
      }
    }
  }

  watch(
    [canConfigure, () => tenantQueryContext.generation, () => tenantQueryContext.changing],
    () => {
      reset()
      const number = requestNumber
      queueMicrotask(() => {
        if (active(number)) void load()
      })
    },
    { immediate: true, flush: 'sync' }
  )
  if (getCurrentScope())
    onScopeDispose(() => {
      disposed = true
      reset()
    })

  return {
    draft,
    snapshot: readonly(snapshot),
    busy: readonly(busy),
    error: readonly(error),
    message: readonly(message),
    needsReload: readonly(needsReload),
    uncertainSave: readonly(uncertainSave),
    newIntent,
    tested,
    canTest,
    canSave,
    load,
    testConnection,
    save
  }
}
