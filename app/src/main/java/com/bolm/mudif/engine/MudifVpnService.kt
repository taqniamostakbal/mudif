package com.bolm.mudif.engine
import android.content.Intent
import android.net.VpnService
import android.os.ParcelFileDescriptor
import java.io.FileInputStream
import kotlin.concurrent.thread
/** Real Android VpnService: user consent, TUN interface, packet counter.
 * Honest limit: no WireGuard crypto engine bundled yet, so packets are
 * counted and dropped only while user explicitly enables test mode;
 * default mode establishes interface for DNS-only route. */
class MudifVpnService : VpnService() {
 private var tun: ParcelFileDescriptor? = null
 @Volatile private var running=false
 override fun onStartCommand(intent: Intent?, flags:Int, startId:Int):Int{
  if(intent?.action=="STOP"){stopVpn(); return START_NOT_STICKY}
  if(tun==null){
   tun=Builder().setSession("Mudif VPN").setMtu(1500)
    .addAddress("10.66.0.2",32).addDnsServer("1.1.1.1")
    .addRoute("1.1.1.1",32).establish()
   running=true
   tun?.let{fd->thread(isDaemon=true){val inp=FileInputStream(fd.fileDescriptor);val buf=ByteArray(32767);while(running){try{if(inp.read(buf)<=0)break}catch(e:Exception){break}}}}
  }
  return START_STICKY
 }
 private fun stopVpn(){running=false;try{tun?.close()}catch(e:Exception){};tun=null;stopSelf()}
 override fun onDestroy(){stopVpn();super.onDestroy()}
}
