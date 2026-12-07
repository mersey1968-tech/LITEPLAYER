package com.example.liteplayer

import android.opengl.GLES11Ext
import android.opengl.GLES30
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** FSRCNNX x2 8-0-4-1: 14 pretrained OpenGL ES inference stages. */
internal class FsrcnnxPipeline(raw: String) {
    private data class Stage(val inputs: List<String>, val output: String, val scaled: Boolean, val program: Int)
    private data class Target(val texture: Int, val fbo: Int, val w: Int, val h: Int)
    private val stages = mutableListOf<Stage>()
    private val inputProducers = mutableListOf<IntArray>()
    private var maxInputUnits = 1
    private val inputLocations = mutableListOf<IntArray>()
    private val sizeLocations = mutableListOf<Int>()
    private val matrixLocations = mutableListOf<Int>()
    private val drawLocations = mutableListOf<Int>()
    private fun resolveStageInputs() {
        val producers = HashMap<String, Int>()
        stages.forEachIndexed { idx, stage ->
            maxInputUnits = maxOf(maxInputUnits,stage.inputs.size)
            inputProducers.add(IntArray(stage.inputs.size) { unit ->
                val name = stage.inputs[unit]
                if (name == "LUMA") -1 else producers[name] ?: error("Missing network input "+name)
            })
            inputLocations.add(IntArray(stage.inputs.size) { unit -> uniformLocation(stage.program, "u_"+stage.inputs[unit]) })
            sizeLocations.add(uniformLocation(stage.program, "uSize"))
            matrixLocations.add(if ("LUMA" in stage.inputs) uniformLocation(stage.program, "uMatrix") else -1)
            drawLocations.add(attributeLocation(stage.program))
            producers[stage.output] = idx
        }
    }

    private val scalarUniforms = HashMap<Int, HashMap<Int, Long>>()
    private fun changed(program: Int, loc: Int, bits: Long): Boolean {
        if (loc < 0) return false
        return scalarUniforms.getOrPut(program) { HashMap() }.put(loc, bits) != bits
    }
    private fun setUniform1i(program: Int, name: String, x: Int) {
        val loc = uniformLocation(program, name)
        if (changed(program, loc, x.toLong())) GLES30.glUniform1i(loc, x)
    }
    private fun setUniform1f(program: Int, name: String, x: Float) {
        val loc = uniformLocation(program, name)
        if (changed(program, loc, x.toRawBits().toLong())) GLES30.glUniform1f(loc, x)
    }
    private fun setUniform2f(program: Int, name: String, x: Float, y: Float) {
        val loc = uniformLocation(program, name)
        val bits = (x.toRawBits().toLong() shl 32) or (y.toRawBits().toLong() and 0xffffffffL)
        if (changed(program, loc, bits)) GLES30.glUniform2f(loc, x, y)
    }
    private var inferenceValid = false
    private var inferenceVideo = -1
    private val inferenceMatrix = FloatArray(16)

    // Locations remain valid for the lifetime of each linked program.
    // Per-pipeline cache, used only on its owning GL thread.
    private val uniformLocations = HashMap<Int, HashMap<String, Int>>()
    private val attributeLocations = HashMap<Int, Int>()
    private fun uniformLocation(program: Int, name: String): Int =
        uniformLocations.getOrPut(program) { HashMap() }.getOrPut(name) {
            GLES30.glGetUniformLocation(program, name)
        }
    private fun attributeLocation(program: Int): Int =
        attributeLocations.getOrPut(program) {
            GLES30.glGetAttribLocation(program, "position")
        }

    private val targets = mutableListOf<Target>()
    private val vertices=ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer()
        .apply { put(floatArrayOf(-1f,-1f,1f,-1f,-1f,1f,1f,1f));position(0) }
    private var composite=0
    private var geometryBuffer=0
    private val geometryVaos=HashMap<Int,Int>()
    private fun prepareGeometry() {
        val ids=IntArray(1)
        GLES30.glGenBuffers(1,ids,0)
        geometryBuffer=ids[0]
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER,geometryBuffer)
        vertices.position(0)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER,32,vertices,GLES30.GL_STATIC_DRAW)
        for (loc in (drawLocations+attributeLocation(composite)).distinct()) {
            check(loc>=0)
            GLES30.glGenVertexArrays(1,ids,0)
            geometryVaos[loc]=ids[0]
            GLES30.glBindVertexArray(ids[0])
            GLES30.glEnableVertexAttribArray(loc)
            GLES30.glVertexAttribPointer(loc,2,GLES30.GL_FLOAT,false,0,0)
        }
        GLES30.glBindVertexArray(0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER,0)
    }
    private val uploadedMatrices=HashMap<Int,FloatArray>()
    private fun uploadMatrix(program:Int,location:Int,matrix:FloatArray) {
        if(location<0)return
        val previous=uploadedMatrices[program]
        if(previous==null || !previous.contentEquals(matrix)) {
            GLES30.glUniformMatrix4fv(location,1,false,matrix,0)
            if(previous==null) uploadedMatrices[program]=matrix.copyOf()
            else matrix.copyInto(previous)
        }
    }
    private lateinit var cached2D:IntArray
    private lateinit var cachedExternal:IntArray

    private var allocatedW=0
    private var allocatedH=0
    private val vertexShader="""#version 300 es
        in vec2 position;out vec2 uv;
        void main(){uv=position*0.5+0.5;gl_Position=vec4(position,0.,1.);}
    """
    init {
        val sections=raw.split("//!HOOK ").drop(1)
        check(sections.size==14 || sections.size==26){"Unsupported FSRCNNX shader stage count: " + sections.size}
        for(section in sections) {
            val header=section.substringBefore("vec4 hook()")
            val binds=Regex("//!BIND ([A-Z0-9]+)").findAll(header).map{it.groupValues[1]}.toList()
            val save=Regex("//!SAVE ([A-Z0-9]+)").find(header)?.groupValues?.get(1)?:"FINAL"
            val scaled=header.contains("//!WIDTH")
            val defs=StringBuilder()
            for(name in binds) {
                if(name=="LUMA") {
                    defs.append("uniform samplerExternalOES u_LUMA;uniform mat4 uMatrix;\n")
                    defs.append("float LUMA_texOff(vec2 d){vec3 c=texture(u_LUMA,(uMatrix*vec4(uv+d/uSize,0.,1.)).xy).rgb;return dot(c,vec3(0.2126,0.7152,0.0722));}\n")
                    defs.append("float LUMA_texOff(int n){return LUMA_texOff(vec2(0.));}\n")
                } else {
                    defs.append("uniform sampler2D u_").append(name).append(";\n")
                    defs.append("vec4 ").append(name).append("_texOff(vec2 d){return texture(u_").append(name).append(",uv+d/uSize);}\n")
                    defs.append("vec4 ").append(name).append("_texOff(int n){return texture(u_").append(name).append(",uv);}\n")
                    defs.append("vec4 ").append(name).append("_tex(vec2 p){return texture(u_").append(name).append(",p);}\n")
                    defs.append("#define ").append(name).append("_pos uv\n#define ").append(name).append("_size uSize\n#define ").append(name).append("_pt (1.0/uSize)\n")
                }
            }
            val fragment="#version 300 es\n"+
                (if(binds.contains("LUMA"))"#extension GL_OES_EGL_image_external_essl3 : require\n" else "")+
                "precision highp float;in vec2 uv;out vec4 outputColor;uniform vec2 uSize;\n"+
                defs.toString()+"\nvec4 hook()"+section.substringAfter("vec4 hook()")+
                "\nvoid main(){outputColor=hook();}"
            stages.add(Stage(binds,save,scaled,link(vertexShader,fragment)))
        }
        resolveStageInputs()
        composite=link(vertexShader,"""#version 300 es
            #extension GL_OES_EGL_image_external_essl3 : require
            precision highp float;
            uniform sampler2D uNeural;uniform samplerExternalOES uVideo;
            uniform mat4 uMatrix;uniform float uDiagnostic;
            uniform vec2 uSourceTexel;
            uniform vec2 uNeuralSize;
            uniform float uOriginalFrameHeight;
            uniform float uCubicNeural;
            uniform float uHdr;
            uniform float uShiningEnhanced;
            in vec2 uv;out vec4 outColor;
            // BT.709 linear RGB to BT.2020 linear RGB, then ST 2084 (PQ).
            vec3 sdrToHdr10(vec3 rgb) {
            vec3 linear709=pow(clamp(rgb,0.,1.),vec3(2.4));
            float y=dot(linear709,vec3(.2126,.7152,.0722));
            float knee=smoothstep(.45,1.,y);
            float gain=203.+397.*knee*knee;
            mat3 m=mat3(.627404,.069097,.016391,
                        .329283,.919540,.088013,
                        .043313,.011362,.895595);
            vec3 n=max(m*linear709,vec3(0.))*gain/10000.;
            vec3 t=pow(n,vec3(.1593017578125));
            return pow((.8359375+18.8515625*t)/(1.+18.6875*t),vec3(78.84375));
        }
            // Four bilinear fetches approximate the 16-tap cubic reconstruction.
            // Run only when 720p neural 2x output (1440p) needs a final
            // 1.5x enlargement to 2160p. Avoid ringing beyond local extrema.
            // Fixed fractional-delay FIR phases for exact 3:2 enlargement.
            // Constrained passband fit: DC gain and first moment preserved,
            // symmetric mirrored phases; non-cubic coefficients.
            vec3 phaseWeights(float f) {
                return f<0.3333333?vec3(-.082,-.057,.17442201):
                       f>0.6666667?vec3(-.057,-.082,.82557799):
                                      vec3(-.120,-.120,.5);
            }
            float polyphaseNeural(vec2 pos) {
                vec2 x=pos*uNeuralSize-.5;
                vec2 base=floor(x);
                vec2 f=fract(x);
                vec3 wx=phaseWeights(f.x),wy=phaseWeights(f.y);
                vec2 pt=1.0/uNeuralSize;
                vec2 c=(base+vec2(wx.z,wy.z)+.5)*pt;
                float m=texture(uNeural,c).r;
                float l=texture(uNeural,vec2((base.x-.5)*pt.x,c.y)).r;
                float r=texture(uNeural,vec2((base.x+2.5)*pt.x,c.y)).r;
                float b=texture(uNeural,vec2(c.x,(base.y-.5)*pt.y)).r;
                float t=texture(uNeural,vec2(c.x,(base.y+2.5)*pt.y)).r;
                // Cross-separable approximation: five reads rather than
                // nine; omit products of the small outer signed lobes.
                float y=m+dot(vec4(l-m,r-m,b-m,t-m),vec4(wx.xy,wy.xy));
                float lo=min(m,min(min(l,r),min(b,t)));
                float hi=max(m,max(max(l,r),max(b,t)));
                return clamp(y,lo-.012,hi+.012);
            }
            void main(){
                float y=uCubicNeural>0.5?polyphaseNeural(uv):texture(uNeural,uv).r;
                vec3 rawRgb=texture(uVideo,(uMatrix*vec4(uv,0.,1.)).xy).rgb;
                vec3 rgb=rawRgb;
                // Automatic, conservative spatial denoising for compressed
                // television: only average nearby pixels with similar colour.
                // Protect texture, line detail and high-contrast boundaries.
                vec3 weighted=rawRgb;
                float total=1.;
                float variation=0.;
                vec4 sourceCross=vec4(0.);
                for(int i=0;i<4;i++) {
                    vec2 shift=(i==0?vec2(uSourceTexel.x,0.) :
                                i==1?vec2(-uSourceTexel.x,0.) :
                                i==2?vec2(0.,uSourceTexel.y) :
                                     vec2(0.,-uSourceTexel.y));
                    vec3 n=texture(uVideo,(uMatrix*vec4(uv+shift,0.,1.)).xy).rgb;
                    sourceCross[i]=dot(n,vec3(0.2126,0.7152,0.0722));
                    float delta=dot(abs(n-rawRgb),vec3(.25,.5,.25));
                    float rangeWeight=exp(-delta*delta*900.);
                    weighted+=rangeWeight*n;
                    total+=rangeWeight;
                    variation+=delta;
                }
                float detailProtection=1.0-smoothstep(.028,.095,variation*.25);
                rgb=mix(rawRgb,weighted/total,mix(0.22,0.08,1.0-smoothstep(770.0,910.0,uOriginalFrameHeight))*detailProtection);
                float orig=dot(rgb,vec3(0.2126,0.7152,0.0722));
                // Constrain learned detail to the source neighbourhood near
                // contrast edges: prevent dark/bright ringing without
                // applying indiscriminate sharpening or destroying film grain.
                vec2 sx=vec2(uSourceTexel.x,0.);
                vec2 sy=vec2(0.,uSourceTexel.y);
                float minY=orig;
                float maxY=orig;
                float localMeanY=orig;
                for(int i=0;i<4;i++) {
                    float l=sourceCross[i];
                    minY=min(minY,l);maxY=max(maxY,l);
                    localMeanY+=l;
                }
                localMeanY*=0.2;
                float contrast=maxY-minY;
                float edge=smoothstep(0.12,0.32,contrast);
                float margin=mix(0.075,0.018,edge);
                float protectedY=clamp(y,minY-margin,maxY+margin);
                // Increase useful learned high-frequency reconstruction while
                // constraining the residual to avoid etched bright outlines.
                float modelResidual=clamp(protectedY-orig,-.095,.095);
                float textureGate=smoothstep(.015,.055,contrast) *
                                  (1.0-smoothstep(.20,.42,contrast));
                // Stronger learned reconstruction specifically for soft TV
                // material. Preserve the successful 1080p behavior untouched.
                float tvDetailFactor=1.0+0.55*
                    (1.0-smoothstep(770.0,910.0,uOriginalFrameHeight));
                // Improve already-learned neural residuals on detailed
                // 720p television textures. No extra GPU texture fetch.
                float tvTextureStrength=1.0+1.55*
                    (1.0-smoothstep(770.0,910.0,uOriginalFrameHeight));
                float naturalDetailBoost=clamp(
                    modelResidual*.22*tvDetailFactor*tvTextureStrength*
                    textureGate,-mix(.024,.045,1.0-smoothstep(770.0,910.0,uOriginalFrameHeight)),
                    mix(.024,.045,1.0-smoothstep(770.0,910.0,uOriginalFrameHeight)));
                float finalY=mix(y,protectedY,edge)+naturalDetailBoost;
                // Subtle adaptive microcontrast for TV episodes: use 5 samples
                // already gathered for anti-halo protection, no extra texture
                // fetches. Lift true textured midtones but not flat compression
                // noise, shadow blacks, clipped highlights or hard edge halos.
                float textureMask=smoothstep(.025,.075,contrast);
                float edgeMask=1.0-smoothstep(.19,.37,contrast);
                float toneMask=smoothstep(.06,.20,orig) *
                               (1.0-smoothstep(.82,.96,orig));
                // Modest source-dependent microcontrast. The existing
                // texture/edge masks prevent flat wall noise and black halos.
                float tvContrastFactor=1.0+0.30*
                    (1.0-smoothstep(770.0,910.0,uOriginalFrameHeight));
                // More midtone definition from the same original
                // neighbourhood already sampled for anti-halo protection.
                float tvLocalStrength=1.0+0.20*
                    (1.0-smoothstep(770.0,910.0,uOriginalFrameHeight));
                float microBoost=clamp(
                    (finalY-localMeanY)*.11*tvContrastFactor*
                    tvLocalStrength,-.017,.017);
                finalY=clamp(finalY+microBoost*(1.0+.08*uShiningEnhanced)*textureMask*edgeMask*toneMask,
                             minY-.025,maxY+.025);
                vec3 reconstructed=clamp(rgb+vec3(finalY-orig),0.,1.);
                // Mild nonlinear SDR shadow toe: preserves black at 0, leaves
                // mids and highlights alone. More pronounced for soft SD/720p
                // television than high-quality 1080p masters.
                float lowRes=1.0-smoothstep(770.,910.,uOriginalFrameHeight);
                float shadowRange=1.0-smoothstep(.020,.275,finalY);
                // Slightly fuller near-black density only on 720p sources;
                // flat zero remains zero and the toe fades before midtones.
                float shadowDepth=.045+lowRes*.047;
                reconstructed*=1.0;
                float tone=dot(reconstructed,vec3(.2126,.7152,.0722));
                vec3 chroma=reconstructed-vec3(tone);
                reconstructed=clamp(reconstructed+uShiningEnhanced*(0.0*chroma+vec3(0.0*tone*(1.-tone)*(2.*tone-1.))),0.,1.);
                outColor=vec4(uHdr>0.5?sdrToHdr10(reconstructed):reconstructed,1.);
                if(uDiagnostic>0.5 && uv.x<0.2 && uv.y>0.91)
                    outColor=vec4(1.,0.,1.,1.);
            }
        """)
        prepareGeometry()
        cached2D=IntArray(maxInputUnits)
        cachedExternal=IntArray(maxInputUnits)
    }
    private fun link(v:String,f:String):Int {
        fun compile(type:Int,body:String):Int {
            val id=GLES30.glCreateShader(type);GLES30.glShaderSource(id,body);GLES30.glCompileShader(id)
            val ok=IntArray(1);GLES30.glGetShaderiv(id,GLES30.GL_COMPILE_STATUS,ok,0)
            check(ok[0]==GLES30.GL_TRUE){GLES30.glGetShaderInfoLog(id)}
            return id
        }
        val vs=compile(GLES30.GL_VERTEX_SHADER,v);val fs=compile(GLES30.GL_FRAGMENT_SHADER,f)
        val id=GLES30.glCreateProgram();GLES30.glAttachShader(id,vs);GLES30.glAttachShader(id,fs)
        GLES30.glLinkProgram(id);val ok=IntArray(1)
        GLES30.glGetProgramiv(id,GLES30.GL_LINK_STATUS,ok,0)
        GLES30.glDeleteShader(vs);GLES30.glDeleteShader(fs)
        check(ok[0]==GLES30.GL_TRUE){GLES30.glGetProgramInfoLog(id)}
        return id
    }
    private fun allocate(w:Int,h:Int):Target {
        val id=IntArray(1);GLES30.glGenTextures(1,id,0);val tex=id[0]
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D,tex)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D,GLES30.GL_TEXTURE_MIN_FILTER,GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D,GLES30.GL_TEXTURE_MAG_FILTER,GLES30.GL_NEAREST)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D,GLES30.GL_TEXTURE_WRAP_S,GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D,GLES30.GL_TEXTURE_WRAP_T,GLES30.GL_CLAMP_TO_EDGE)
        GLES30.glTexImage2D(GLES30.GL_TEXTURE_2D,0,GLES30.GL_RGBA16F,w,h,0,GLES30.GL_RGBA,GLES30.GL_HALF_FLOAT,null)
        GLES30.glGenFramebuffers(1,id,0);val fbo=id[0]
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER,fbo)
        GLES30.glFramebufferTexture2D(GLES30.GL_FRAMEBUFFER,GLES30.GL_COLOR_ATTACHMENT0,GLES30.GL_TEXTURE_2D,tex,0)
        check(GLES30.glCheckFramebufferStatus(GLES30.GL_FRAMEBUFFER)==GLES30.GL_FRAMEBUFFER_COMPLETE){"FSRCNNX requires RGBA16F framebuffer"}
        return Target(tex,fbo,w,h)
    }
    private fun draw(program:Int, cachedLocation:Int = -1) {
        val loc=if(cachedLocation>=0)cachedLocation else attributeLocation(program)
        GLES30.glBindVertexArray(geometryVaos.getValue(loc))
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP,0,4)
        GLES30.glBindVertexArray(0)
    }
    private fun ensureSize(w:Int,h:Int) {
        if(w==allocatedW && h==allocatedH)return
        releaseTargets();allocatedW=w;allocatedH=h
        // Resolve producer versions first: model hook names are overwritten
        // by later layers, so name-only lifetime tracking is unsafe.
        val producer=mutableMapOf<String,Int>()
        val lastRead=IntArray(stages.size){ it }
        stages.forEachIndexed { idx,stage ->
            stage.inputs.forEach { name ->
                if (name != "LUMA") {
                    val source = producer[name] ?: error("Missing neural input " + name)
                    lastRead[source] = idx
                }
            }
            producer[stage.output] = idx
        }
        // Final learned luma remains live through the separate composite draw.
        lastRead[lastRead.lastIndex] = stages.size
        val free=mutableListOf<Target>()
        var reused=0
        stages.forEachIndexed { idx,stage ->
            // Previous stage's framebuffer output is now safe to reuse only
            // if no FUTURE shader reads its contents. Never use an input
            // texture simultaneously as this stage's render attachment.
            if (idx>0) for (prior in 0 until idx) {
                if (lastRead[prior] == idx-1) free.add(targets[prior])
            }
            val tw=if(stage.scaled) 2*w else w
            val th=if(stage.scaled) 2*h else h
            val existing=if (idx == stages.lastIndex) -1 else free.indexOfFirst { it.w==tw && it.h==th }
            val target=if(existing>=0) {
                reused++
                free.removeAt(existing)
            } else allocate(tw,th)
            targets.add(target)
        }
        Unit
        // Preserve the original final texture's GL_LINEAR filter for the
        // exact same four-tap cubic final reconstruction.
        targets.lastOrNull()?.let {
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D,it.texture)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D,GLES30.GL_TEXTURE_MIN_FILTER,GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D,GLES30.GL_TEXTURE_MAG_FILTER,GLES30.GL_LINEAR)
        }
    }
    // Allocate all RGBA16F inference targets on the GL thread before the
    // decoder Surface is offered to Media3. No pixel or timing changes.
    fun prepareTargets(w:Int,h:Int) {
        ensureSize(w,h)
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER,0)
        Unit
    }

    fun render(video:Int,matrix:FloatArray,w:Int,h:Int,outW:Int,outH:Int,diagnostic:Boolean,hdr:Boolean=false,outputFbo:Int=0,
               originalFrameHeight:Int=h, reuseInference:Boolean=false) {
        val canReuse = reuseInference && inferenceValid && allocatedW == w &&
            allocatedH == h && inferenceVideo == video && inferenceMatrix.contentEquals(matrix)
        ensureSize(w,h)
        if (!canReuse) {
        var activeUnit = -1
        val bound2D = cached2D.apply { fill(-1) }
        val boundExternal = cachedExternal.apply { fill(-1) }
        var viewportW = -1
        var viewportH = -1
        stages.forEachIndexed { idx,stage ->
            val t=targets[idx]
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER,t.fbo)
            if (viewportW != t.w || viewportH != t.h) {
                GLES30.glViewport(0,0,t.w,t.h)
                viewportW = t.w
                viewportH = t.h
            }
            GLES30.glUseProgram(stage.program)
            val sizeBits=(w.toFloat().toRawBits().toLong() shl 32) or (h.toFloat().toRawBits().toLong() and 0xffffffffL)
            if (changed(stage.program,sizeLocations[idx],sizeBits))
                GLES30.glUniform2f(sizeLocations[idx],w.toFloat(),h.toFloat())
            stage.inputs.forEachIndexed { unit,name ->
                val sourceIndex=inputProducers[idx][unit]
                val texture=if(sourceIndex<0)video else targets[sourceIndex].texture
                val bindings=if(sourceIndex<0)boundExternal else bound2D
                if (bindings[unit]!=texture) {
                    if (activeUnit!=unit) {
                        GLES30.glActiveTexture(GLES30.GL_TEXTURE0+unit)
                        activeUnit=unit
                    }
                    GLES30.glBindTexture(if(sourceIndex<0)GLES11Ext.GL_TEXTURE_EXTERNAL_OES else GLES30.GL_TEXTURE_2D,texture)
                    bindings[unit]=texture
                }
                if (changed(stage.program,inputLocations[idx][unit],unit.toLong())) GLES30.glUniform1i(inputLocations[idx][unit],unit)
            }
            if(stage.inputs.contains("LUMA"))
                uploadMatrix(stage.program,matrixLocations[idx],matrix)
            draw(stage.program,drawLocations[idx])
        }
        inferenceValid = true
        inferenceVideo = video
        matrix.copyInto(inferenceMatrix)
        }
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER,outputFbo)
        GLES30.glViewport(0,0,outW,outH);GLES30.glUseProgram(composite)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D,targets.last().texture)
        setUniform1i(composite,"uNeural",0)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE1)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,video)
        setUniform1i(composite,"uVideo",1)
        uploadMatrix(composite,uniformLocation(composite,"uMatrix"),matrix)
        setUniform2f(composite,"uSourceTexel",1f/w.toFloat(),1f/h.toFloat())
        val neural=targets.last()
        setUniform2f(composite,"uNeuralSize",neural.w.toFloat(),neural.h.toFloat())
        setUniform1f(composite,"uOriginalFrameHeight",
            originalFrameHeight.toFloat())
        val cubic720=h <= 800 && outW*2 == neural.w*3 && outH*2 == neural.h*3
        setUniform1f(composite,"uCubicNeural",if(cubic720) 1f else 0f)
        setUniform1f(composite,"uDiagnostic",if(diagnostic)1f else 0f)
        setUniform1f(composite,"uHdr",if(hdr)1f else 0f)
        setUniform1f(composite,"uShiningEnhanced",if(ShiningPresentation.enhanced)1f else 0f)
        draw(composite)
        check(GLES30.glGetError()==GLES30.GL_NO_ERROR){"FSRCNNX GPU render failed"}
    }
    private fun releaseTargets(){
        inferenceValid = false
        // Multiple stage outputs can now refer to the same physical target.
        // Delete each physical allocation exactly once.
        targets.distinctBy{it.texture}.forEach {
            GLES30.glDeleteTextures(1,intArrayOf(it.texture),0)
            GLES30.glDeleteFramebuffers(1,intArrayOf(it.fbo),0)
        }
        targets.clear()
    }
    fun close(){
        geometryVaos.values.forEach { GLES30.glDeleteVertexArrays(1,intArrayOf(it),0) }
        geometryVaos.clear()
        GLES30.glDeleteBuffers(1,intArrayOf(geometryBuffer),0)
        uploadedMatrices.clear()
        releaseTargets();stages.forEach{GLES30.glDeleteProgram(it.program)}
        GLES30.glDeleteProgram(composite)
    }
}
