package com.example.liteplayer

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.os.SystemClock
import android.net.wifi.WifiManager
import android.content.Context
import java.net.*
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Document

internal class DlnaBrowser(private val activity: Activity, private val play: (Uri)->Unit) {
    data class Server(val name:String,val control:URL,val service:String)
    data class Item(val id:String,val title:String,val folder:Boolean,val url:String?)
    private class Job {
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        @Volatile var connection: HttpURLConnection? = null
        @Volatile var thread: Thread? = null
        fun check() {
            if (cancelled.get() || Thread.currentThread().isInterrupted)
                throw java.io.InterruptedIOException("DLNA operation cancelled")
        }
        fun cancel() {
            cancelled.set(true)
            thread?.interrupt()
            val c = connection
            if (c != null) Thread { c.disconnect() }.start()
        }
    }
    private var activeJob: Job? = null
    private var activeDialog: AlertDialog? = null
    private val workerJob = ThreadLocal<Job>()
    fun cancel() {
        activeJob?.cancel()
        activeJob = null
        activeDialog?.dismiss()
        activeDialog = null
    }
    private fun checkCancelled() { workerJob.get()?.check() }
    private fun xml(bytes:ByteArray):Document {
        val f=DocumentBuilderFactory.newInstance()
        f.isNamespaceAware=true
        f.isExpandEntityReferences=false
        runCatching { f.isXIncludeAware=false }
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true)
        f.setFeature("http://xml.org/sax/features/external-general-entities",false)
        f.setFeature("http://xml.org/sax/features/external-parameter-entities",false)
        runCatching { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl",true) }
        runCatching { f.setFeature("http://xml.org/sax/features/external-general-entities",false) }
        runCatching { f.setFeature("http://xml.org/sax/features/external-parameter-entities",false) }
        require(!String(bytes, Charsets.UTF_8).contains("<!DOCTYPE",true)) { "DOCTYPE rejected" }
        val builder=f.newDocumentBuilder()
        builder.setEntityResolver { _, _ -> org.xml.sax.InputSource(java.io.StringReader("")) }
        require(bytes.size <= 4*1024*1024) { "XML response too large" }
        val doc=builder.parse(bytes.inputStream())
        val todo=java.util.ArrayDeque<Pair<org.w3c.dom.Node,Int>>()
        todo.add(doc to 0)
        var count=0
        while(todo.isNotEmpty()){
            val (node,depth)=todo.removeFirst()
            require(++count <= 60000 && depth <= 64) { "XML complexity limit exceeded" }
            var child=node.firstChild
            while(child!=null){todo.add(child to (depth+1));child=child.nextSibling}
        }
        return doc
    }
    private fun Element.field(name:String):String =
        getElementsByTagNameNS("*",name).item(0)?.textContent?.trim().orEmpty()
    private fun request(url:URL, body:String?=null, service:String=""):ByteArray {
        require((url.protocol=="http" || url.protocol=="https") && url.userInfo==null)
        checkCancelled()
        val c=url.openConnection() as HttpURLConnection
        val job=workerJob.get()
        job?.connection=c
        try {
            checkCancelled()
            c.connectTimeout=3000; c.readTimeout=5000
            c.instanceFollowRedirects=false
            if(body!=null){
                c.requestMethod="POST"; c.doOutput=true
                c.setRequestProperty("Content-Type","text/xml; charset=utf-8")
                c.setRequestProperty("SOAPACTION","\""+service+"#Browse\"")
                c.outputStream.use{it.write(body.toByteArray(Charsets.UTF_8))}
            }
            return c.inputStream.use { input ->
                val out=java.io.ByteArrayOutputStream(); val buf=ByteArray(8192)
                while(true){checkCancelled();val n=input.read(buf);if(n<0)break;require(out.size()+n<=4*1024*1024);out.write(buf,0,n)}
                out.toByteArray()
            }
        } finally {job?.connection=null;c.disconnect()}
    }
    private fun discover():List<Server>{
        val locations=linkedSetOf<String>()
        val wifi=activity.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val lock=wifi?.createMulticastLock("reflite-dlna")
        try {
            runCatching { lock?.acquire() }
            val sockets=mutableListOf<DatagramSocket>()
            try {
                val interfaces=NetworkInterface.getNetworkInterfaces()
                while(interfaces.hasMoreElements()){
                    val nic=interfaces.nextElement()
                    if(!nic.isUp||nic.isLoopback)continue
                    val addresses=nic.inetAddresses
                    while(addresses.hasMoreElements()){
                        val addr=addresses.nextElement()
                        if(addr is Inet4Address && !addr.isLoopbackAddress){
                            runCatching { sockets.add(DatagramSocket(InetSocketAddress(addr,0))) }
                        }
                    }
                }
                if(sockets.isEmpty())sockets.add(DatagramSocket())
                val targets=listOf("ssdp:all","upnp:rootdevice","urn:schemas-upnp-org:device:MediaServer:1","urn:schemas-upnp-org:service:ContentDirectory:1")
                val group=InetAddress.getByName("239.255.255.250")
                fun send(){
                    for(socket in sockets)for(target in targets){
                        val q=("M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nMX: 2\r\nST: "+target+"\r\n\r\n").toByteArray()
                        runCatching{socket.send(DatagramPacket(q,q.size,group,1900))}
                    }
                }
                sockets.forEach{it.soTimeout=100}
                val end=SystemClock.elapsedRealtime()+8000
                var nextSend=0L
                while(SystemClock.elapsedRealtime()<end && locations.size<64){
                    checkCancelled()
                    if(SystemClock.elapsedRealtime()>=nextSend){send();nextSend=SystemClock.elapsedRealtime()+2000}
                    for(socket in sockets){
                        checkCancelled()
                        val p=DatagramPacket(ByteArray(8192),8192)
                        try{socket.receive(p)}catch(e:SocketTimeoutException){continue}
                        String(p.data,0,p.length).lineSequence().firstOrNull{it.startsWith("location:",true)}?.substringAfter(':')?.trim()?.let{locations.add(it)}
                    }
                }
            }finally{sockets.forEach{it.close()}}
        }finally{if(lock?.isHeld==true)lock.release()}
        val errors=mutableListOf<String>()
        val servers=locations.mapNotNull { location -> checkCancelled(); runCatching {
            val u=URL(location);val root=xml(request(u)).documentElement
            val base=root.field("URLBase").takeIf{it.isNotBlank()}?.let{URL(it)}?:u
            val services=root.getElementsByTagNameNS("*","service")
            val service=(0 until services.length).map{services.item(it) as Element}.first{it.field("serviceType").contains(":ContentDirectory:")}
            val serviceType=service.field("serviceType")
            require(Regex("urn:schemas-upnp-org:service:ContentDirectory:[0-9]{1,3}").matches(serviceType))
            val control=URL(base,service.field("controlURL"))
            require(control.protocol in listOf("http","https") && control.userInfo==null && control.host.equals(u.host,true)) { "Unexpected DLNA control host" }
            Server(root.field("friendlyName").ifBlank{u.host}.take(200),control,serviceType)
        }.onFailure { errors.add(location+" : "+(it.message?:it.javaClass.simpleName)) }.getOrNull() }
        if(servers.isEmpty())throw IllegalStateException("SSDP responses: "+locations.size+"; usable media servers: 0\n"+errors.take(5).joinToString("\n"))
        return servers.distinctBy{it.control.toString()}
    }
    private fun browse(s:Server,id:String):List<Item>{
        val safe=id.replace("&","&amp;").replace("<","&lt;").replace(">","&gt;")
        val items=mutableListOf<Item>();var start=0
        while(start<10000){
            checkCancelled()
            val body="""<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body><u:Browse xmlns:u="${s.service}"><ObjectID>$safe</ObjectID><BrowseFlag>BrowseDirectChildren</BrowseFlag><Filter>*</Filter><StartingIndex>$start</StartingIndex><RequestedCount>200</RequestedCount><SortCriteria></SortCriteria></u:Browse></s:Body></s:Envelope>"""
            val response=xml(request(s.control,body,s.service)).documentElement
            val result=response.field("Result");if(result.isBlank())break
            val nodes=xml(result.toByteArray()).documentElement.childNodes
            for(i in 0 until nodes.length){
                val e=nodes.item(i) as? Element?:continue
                val folder=e.localName=="container"
                val resources=e.getElementsByTagNameNS("*","res")
                val candidates=(0 until resources.length).map{resources.item(it) as Element}.filter{
                    val protocol=it.getAttribute("protocolInfo")
                    protocol.startsWith("http-get:",true) && !protocol.contains("DLNA.ORG_CI=1")
                }
                val res=candidates.firstOrNull{it.getAttribute("protocolInfo").contains("DLNA.ORG_CI=0")}?:candidates.firstOrNull()
                val url=res?.textContent?.trim()?.let{runCatching{URL(s.control,it)}.getOrNull()}?.takeIf{it.protocol=="http"||it.protocol=="https"}?.toString()
                if(folder || (url!=null && e.field("class").contains("videoItem"))) {
                    require(items.size < 10000) { "Too many DLNA entries" }
                    val itemId=e.getAttribute("id")
                    if(itemId.length in 1..4096)items.add(Item(itemId,e.field("title").take(512),folder,url))
                }
            }
            val n=response.field("NumberReturned").toIntOrNull()?:0
            if(n<=0)break
            require(n<=10000-start) { "Invalid DLNA page count" }
            start+=n
            if(start>=(response.field("TotalMatches").toIntOrNull()?:start))break
        }
        return items
    }
    private fun <T> work(title:String, task:()->T, done:(T)->Unit){
        cancel()
        val job=Job()
        activeJob=job
        val dialog=AlertDialog.Builder(activity).setTitle(title).setMessage("Please wait…")
            .setNegativeButton("Cancel"){_,_->cancel()}.create()
        activeDialog=dialog
        dialog.setOnCancelListener{cancel()};dialog.show()
        job.thread=Thread{
            workerJob.set(job)
            val result=try { runCatching { job.check(); task() } }
                finally { workerJob.remove(); job.connection=null }
            activity.runOnUiThread{
                if(activeJob !== job || job.cancelled.get() || activity.isFinishing || activity.isDestroyed)return@runOnUiThread
                activeJob=null;activeDialog=null
                dialog.dismiss()
                result.onSuccess(done).onFailure{AlertDialog.Builder(activity).setTitle("DLNA").setMessage(it.message?:"Network error").setPositiveButton("OK",null).show()}
            }
        }.also{it.start()}
    }
    fun open(){work("Discovering DLNA servers",{discover()}){ servers ->
        if(servers.isEmpty())AlertDialog.Builder(activity).setTitle("DLNA").setMessage("No media servers found").setPositiveButton("OK",null).show()
        else AlertDialog.Builder(activity).setTitle("DLNA servers").setItems(servers.map{it.name}.toTypedArray()){_,i->folder(servers[i],"0",emptyList())}.setNegativeButton("Cancel",null).show()
    }}
    private var resumeFolder: (() -> Unit)? = null
    fun resume(): Boolean { val action=resumeFolder ?: return false; action(); return true }
    private fun folder(s:Server,id:String,parents:List<String>){
        work("Browsing "+s.name,{browse(s,id)}){items->
            AlertDialog.Builder(activity).setTitle(s.name).setItems(items.map{if(it.folder)"[Folder] "+it.title else it.title}.toTypedArray()){_,i->
                val item=items[i];if(item.folder)folder(s,item.id,parents+id)else item.url?.let{resumeFolder={folder(s,id,parents)};play(Uri.parse(it))}
            }.setNegativeButton("Back"){_,_->if(parents.isEmpty())open()else folder(s,parents.last(),parents.dropLast(1))}.show()
        }
    }
}
