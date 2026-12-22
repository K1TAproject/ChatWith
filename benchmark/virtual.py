"""Compile a test-only copy with virtual clock, coroutine dispatcher and a simulated transport.
The DB is fully loaded before each sequence. No source files in the app are overwritten."""
from pathlib import Path
base=Path('shared/src/jvmAndroidMain/kotlin/com/k1taproject/chatwith')
out=Path('.local/bench025/virtual')
out.mkdir(parents=True,exist_ok=True)
s=(base/'ChatEngine.kt').read_text(encoding='utf8')
s=s[:s.index('// Keep')] + s[s.index('open class ChatEngine'):]
s=s.replace('open class ChatEngine(','''internal class Simulation(val clock: kotlinx.coroutines.test.TestCoroutineScheduler,
    val network: suspend (RequestView)->ModelReply, val rng:kotlin.random.Random, ''')
s=s.replace('Dispatchers.IO','kotlinx.coroutines.test.StandardTestDispatcher(clock)').replace('ReplyTiming()','ReplyTiming { clock.currentTime }')
s=s.replace('memories.load()', 'check(memories.ledger.value.receipts.isEmpty()) // already loaded')
s=s.replace('api.reply(profile, key, ready.history, ready.context, capture)','network(ready.view(key))')
s=s.replace('typingDelay(text, if (i == 0) answer.latencyMs else 0)','rng.nextLong(300,801)') # 2-character test replies
assert 'network(ready' in s and 'rng.nextLong' in s
(out/'Simulation.kt').write_text(s,encoding='utf8')
s=(base/'ConversationSession.kt').read_text(encoding='utf8')
(out/'SimSession.kt').write_text(s.replace('abstract class ConversationSession','internal abstract class SimSession').replace('ChatEngine','Simulation'),encoding='utf8')
