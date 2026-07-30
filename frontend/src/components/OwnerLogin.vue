<template>
  <div class="owner-login">
    <button
      class="owner-btn"
      :class="{ active: state.owner }"
      :title="state.owner ? 'Выйти' : 'Войти'"
      @click="onClick"
    >{{ state.owner ? '🔓' : '🔒' }}</button>
    <Transition name="owner-pop">
      <div v-if="formOpen" class="owner-pop">
        <input
          v-model="username"
          placeholder="логин"
          autocomplete="username"
          :disabled="state.loginBusy"
          @keydown.enter="submit"
        />
        <input
          v-model="password"
          type="password"
          placeholder="пароль"
          autocomplete="current-password"
          :disabled="state.loginBusy"
          @keydown.enter="submit"
        />
        <button class="owner-submit" :disabled="state.loginBusy" @click="submit">→</button>
        <div v-if="state.loginError" class="owner-err">{{ state.loginError }}</div>
      </div>
    </Transition>
  </div>
</template>

<script setup>
import { ref } from 'vue'
import { useStore } from '../composables/useStore.js'

const { state, login, logout } = useStore()

const formOpen = ref(false)
const username = ref('')
const password = ref('')

function onClick() {
  if (state.owner) {
    logout()
    return
  }
  formOpen.value = !formOpen.value
  state.loginError = ''
}

async function submit() {
  const ok = await login(username.value, password.value)
  if (ok) {
    formOpen.value = false
    username.value = ''
    password.value = ''
  }
}
</script>

<style scoped>
.owner-login {
  position: fixed;
  bottom: 12px;
  left: 12px;
  z-index: 50;
}
.owner-btn {
  width: 22px;
  height: 22px;
  border: none;
  background: none;
  font-size: 12px;
  line-height: 1;
  opacity: .28;
  cursor: pointer;
  transition: opacity .2s;
  filter: grayscale(1);
}
.owner-btn:hover,
.owner-btn.active {
  opacity: .7;
  filter: none;
}

.owner-pop {
  position: absolute;
  bottom: calc(100% + 6px);
  left: 0;
  display: flex;
  flex-direction: column;
  gap: 6px;
  background: var(--chip);
  border: 1px solid var(--panel-line);
  border-radius: 8px;
  padding: 8px;
  width: 160px;
  box-shadow: 0 8px 24px rgba(0,0,0,.35);
}
.owner-pop input {
  font-family: 'JetBrains Mono', monospace;
  font-size: 12px;
  background: none;
  border: 1px solid var(--panel-line);
  border-radius: 5px;
  padding: 5px 7px;
  color: var(--ink);
  outline: none;
  width: 100%;
}
.owner-pop input:focus { border-color: var(--accent); }
.owner-submit {
  align-self: flex-end;
  background: var(--accent);
  color: #15110a;
  border: none;
  border-radius: 5px;
  padding: 3px 10px;
  font-size: 12px;
  cursor: pointer;
}
.owner-submit:disabled { opacity: .6; cursor: default; }
.owner-err {
  font-family: 'JetBrains Mono', monospace;
  font-size: 11px;
  color: #e06c75;
}

.owner-pop-enter-active { transition: opacity .16s ease, transform .18s cubic-bezier(.16,1,.3,1); }
.owner-pop-leave-active { transition: opacity .12s ease-in; }
.owner-pop-enter-from,
.owner-pop-leave-to { opacity: 0; transform: translateY(6px); }
</style>
