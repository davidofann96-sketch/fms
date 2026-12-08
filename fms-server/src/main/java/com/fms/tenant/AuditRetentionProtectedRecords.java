package com.fms.tenant;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.security.auth.module.NTSystem;
import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;

/** 模块15受控记录。恢复发布者可首次发布本次收据，并可只读重开已发布的原件。 */
final class AuditRetentionProtectedRecords {
    private static final String SYSTEM = "C:\\Windows";
    private static final String SYSTEM32 = SYSTEM + "\\System32";
    private static final String POWERSHELL = SYSTEM32 + "\\WindowsPowerShell\\v1.0";
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_-]{0,127}");
    private static final Pattern ACCOUNT = Pattern.compile("S-1-5-21-(?:[0-9]+-){3}[0-9]+");
    private static final Pattern SERVICE = Pattern.compile("S-1-5-80-(?:[0-9]+-){4}[0-9]+");
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private AuditRetentionProtectedRecords() {}

    static RecordHandle openApproval(String approvalId) { return open("approval", approvalId); }

    static RecordHandle openRecovery(String runId) { return open("recovery", runId); }

    static RecoveryPublication openRecoveryPublisher(String runId) {
        return new RecoveryPublication(runId, open("publish", runId));
    }

    // The bootstrap and the digest come from this class. The fixed script travels via
    // stdin to avoid the Windows CreateProcess command-line size limit.
    private static String bootstrap() {
        try {
            byte[] source = RECORD_SCRIPT.getBytes(StandardCharsets.UTF_8);
            String digest = HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(source));
            String entry = "$ErrorActionPreference='Stop';$b=[Convert]::FromBase64String([Console]::ReadLine());"
                    + "$h=[BitConverter]::ToString([Security.Cryptography.SHA256]::Create().ComputeHash($b)).Replace('-','');"
                    + "if($h -cne '" + digest + "'){exit 1};& ([ScriptBlock]::Create([Text.Encoding]::UTF8.GetString($b)))";
            return Base64.getEncoder().encodeToString(entry.getBytes(StandardCharsets.UTF_16LE));
        } catch (NoSuchAlgorithmException e) {
            throw rejected();
        }
    }

    private static RecordHandle open(String kind, String id) {
        if (id == null || !ID.matcher(id).matches() || !Path.of(POWERSHELL).isAbsolute()) {
            throw rejected();
        }
        String sid = operator();
        ProcessBuilder builder = new ProcessBuilder(POWERSHELL + "\\powershell.exe", "-NoLogo",
                "-NoProfile", "-NonInteractive", "-EncodedCommand", bootstrap());
        builder.directory(Path.of(SYSTEM32).toFile());
        builder.redirectError(ProcessBuilder.Redirect.DISCARD);
        Map<String, String> env = builder.environment();
        env.clear();
        env.put("SystemRoot", SYSTEM);
        env.put("windir", SYSTEM);
        env.put("Path", SYSTEM32);
        env.put("PSModulePath", POWERSHELL + "\\Modules");
        try {
            RecordHandle record = new RecordHandle(builder.start(), sid);
            try {
                record.await(() -> {
                    record.send(Base64.getEncoder().encodeToString(RECORD_SCRIPT.getBytes(StandardCharsets.UTF_8)));
                    record.send(kind);
                    record.send(id);
                    record.send(sid);
                    String publisher = record.output.readLine();
                    if (publisher == null || !(ACCOUNT.matcher(publisher).matches() || SERVICE.matcher(publisher).matches())) {
                        throw rejected();
                    }
                    record.publisher = publisher;
                    boolean publication = "publish".equals(kind);
                    if (publication && !publisher.equals(sid)) { throw rejected(); }
                    String encoded = record.output.readLine();
                    if (encoded == null || encoded.isEmpty() || encoded.length() > 5_592_408) { throw rejected(); }
                    if (!publication || !"ABSENT".equals(encoded)) {
                        record.contents = Base64.getDecoder().decode(encoded);
                    }
                    return null;
                });
                record.verifyCurrent();
                return record;
            } catch (RuntimeException e) {
                record.close();
                throw e;
            }
        } catch (IOException e) {
            throw rejected();
        }
    }

    private static String operator() {
        try {
            String sid = new NTSystem().getUserSID();
            if (sid == null || !(ACCOUNT.matcher(sid).matches() || SERVICE.matcher(sid).matches())) {
                throw rejected();
            }
            return sid;
        } catch (LinkageError | SecurityException e) {
            throw rejected();
        }
    }

    private static IllegalStateException rejected() {
        return new IllegalStateException("Audit retention controlled record unavailable");
    }

    static final class RecoveryPublication implements AutoCloseable {
        private final String runId;
        private final RecordHandle session;

        private RecoveryPublication(String runId, RecordHandle session) {
            this.runId = runId;
            this.session = session;
        }

        String publisherSid() { return session.publisherSid(); }

        synchronized void verifyCurrent() { session.verifyCurrent(); }

        synchronized byte[] existingReceipt() {
            session.requireOpen();
            return session.contents == null ? null : session.bytes();
        }

        synchronized void publish(byte[] receipt) {
            if (session.contents != null) { throw rejected(); }
            verifyCurrent();
            if (receipt == null || receipt.length == 0 || receipt.length > 4_194_304) { throw rejected(); }
            byte[] bytes = receipt.clone();
            try {
                String text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
                JsonNode object = JSON.readTree(text);
                if (object == null || !object.isObject()
                        || !runId.equals(object.path("runId").textValue())
                        || !publisherSid().equals(object.path("producerIdentity").textValue())) {
                    throw rejected();
                }
                session.await(() -> {
                    session.send("PUBLISH");
                    session.send(Base64.getEncoder().encodeToString(bytes));
                    if (!"PUBLISHED".equals(session.output.readLine())) { throw rejected(); }
                    return null;
                });
            } catch (IOException e) {
                throw rejected();
            } finally {
                Arrays.fill(bytes, (byte) 0);
            }
        }

        @Override public synchronized void close() { session.close(); }
    }

    /** 持有记录、机器配置及目录链的 Windows 句柄，直到本次事务使用完毕。 */
    static final class RecordHandle implements AutoCloseable {
        private final String operator;
        private final Process process;
        private final BufferedReader output;
        private final BufferedWriter input;
        private final ExecutorService reader;
        private String publisher;
        private byte[] contents;
        private boolean closed;

        private RecordHandle(Process process, String operator) {
            this.process = process;
            this.operator = operator;
            output = new BufferedReader(new InputStreamReader(process.getInputStream(), StandardCharsets.US_ASCII));
            input = new BufferedWriter(new OutputStreamWriter(process.getOutputStream(), StandardCharsets.US_ASCII));
            reader = Executors.newSingleThreadExecutor(r -> {
                Thread thread = new Thread(r, "audit-retention-record");
                thread.setDaemon(true);
                return thread;
            });
        }

        synchronized byte[] bytes() { requireOpen(); return contents.clone(); }

        synchronized String operatorSid() { requireOpen(); return operator; }

        synchronized String publisherSid() { requireOpen(); return publisher; }

        synchronized void verifyCurrent() {
            requireOpen();
            if (!operator.equals(operator())) {
                close();
                throw rejected();
            }
            await(() -> {
                send("VERIFY");
                if (!"OK".equals(output.readLine())) {
                    throw rejected();
                }
                return null;
            });
        }

        private void requireOpen() {
            if (closed || !process.isAlive()) {
                throw rejected();
            }
        }

        private void send(String value) throws IOException {
            input.write(value);
            input.newLine();
            input.flush();
        }

        private void await(Callable<Void> call) {
            Future<Void> pending = reader.submit(call);
            try {
                pending.get(20, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                close();
                Thread.currentThread().interrupt();
                throw rejected();
            } catch (TimeoutException | ExecutionException e) {
                close();
                throw rejected();
            }
        }

        @Override
        public synchronized void close() {
            if (closed) {
                return;
            }
            closed = true;
            process.destroyForcibly();
            reader.shutdownNow();
            if (contents != null) { Arrays.fill(contents, (byte) 0); }
            try {
                input.close();
            } catch (IOException ignored) { /* Process has already stopped. */ }
            try {
                output.close();
            } catch (IOException ignored) { /* Process has already stopped. */ }
        }
    }

    // Windows PowerShell 5.1 / .NET Framework. Native handles pin every component
    // without share-delete. Configuration and record handles also deny share-write.
    // The publisher writes only relative to the pinned recovery run directory.
    private static final String RECORD_SCRIPT = """
        $ErrorActionPreference='Stop'
        Set-StrictMode -Version Latest
        $PSModuleAutoLoadingPreference='None'
        Import-Module 'C:\\Windows\\System32\\WindowsPowerShell\\v1.0\\Modules\\Microsoft.PowerShell.Utility\\Microsoft.PowerShell.Utility.psd1' -ErrorAction Stop
        # Bind fixed OS calls in memory. No compiler or temporary DLL.
        $an=[Reflection.AssemblyName]::new('FmsRetentionHandles')
        $mod=[AppDomain]::CurrentDomain.DefineDynamicAssembly($an,'Run').DefineDynamicModule('handles')
        $tb=$mod.DefineType('FmsFileHandles','Public, Abstract, Sealed')
        function Native([string]$n,[string]$dll,[type]$ret,[type[]]$params) {
            $m=$tb.DefinePInvokeMethod($n,$dll,[Reflection.MethodAttributes]'Public, Static, PinvokeImpl',
                [Reflection.CallingConventions]::Standard,$ret,$params,
                [Runtime.InteropServices.CallingConvention]::Winapi,[Runtime.InteropServices.CharSet]::Unicode)
            $m.SetImplementationFlags($m.GetMethodImplementationFlags() -bor [Reflection.MethodImplAttributes]::PreserveSig)
        }
        $handle=[Microsoft.Win32.SafeHandles.SafeFileHandle]
        $ptr=[IntPtr]
        $refptr=$ptr.MakeByRefType()
        Native CreateFileW kernel32.dll $handle @([string],[uint32],[uint32],$ptr,[uint32],[uint32],$ptr)
        Native GetFileInformationByHandleEx kernel32.dll ([bool]) @($handle,[int],$ptr,[uint32])
        Native GetFinalPathNameByHandleW kernel32.dll ([uint32]) @($handle,[Text.StringBuilder],[uint32],[uint32])
        Native GetDriveTypeW kernel32.dll ([uint32]) @([string])
        Native GetSecurityInfo advapi32.dll ([uint32]) @($handle,[int],[uint32],$ptr,$ptr,$ptr,$ptr,$refptr)
        Native GetSecurityDescriptorLength advapi32.dll ([uint32]) @($ptr)
        Native LocalFree kernel32.dll $ptr @($ptr)
        Native NtCreateFile ntdll.dll ([int]) @($refptr,[uint32],$ptr,$ptr,$ptr,[uint32],[uint32],[uint32],[uint32],$ptr,[uint32])
        Native NtSetInformationFile ntdll.dll ([int]) @($handle,$ptr,$ptr,[uint32],[uint32])
        Native SetFileInformationByHandle kernel32.dll ([bool]) @($handle,[int],$ptr,[uint32])
        $api=$tb.CreateType()
        $marshal=[Runtime.InteropServices.Marshal]
        $z=[IntPtr]::Zero
        $machine=@('S-1-5-18','S-1-5-32-544',
            'S-1-5-80-956008885-3418522649-1831038044-1853292631-2271478464')
        $token=[Security.Principal.WindowsIdentity]::GetCurrent()
        $user=$token.User.Value
        $membership=@($user)+@($token.Groups | ForEach-Object {$_.Value})
        function Demand([bool]$v) { if (-not $v) { throw 'Untrusted record' } }
        function CheckDescriptor($entry) {
            $h=$entry.Handle
            $ownerAllowed=$entry.Owners
            $buf=[Text.StringBuilder]::new(32768)
            $n=$api::GetFinalPathNameByHandleW($h,$buf,$buf.Capacity,0)
            Demand ($n -gt 0 -and $n -lt $buf.Capacity -and
                [string]::Equals($buf.ToString(),('\\\\?\\'+$entry.Path),[StringComparison]::OrdinalIgnoreCase))
            $data=$marshal::AllocHGlobal(32)
            try {
                # FileAttributeTagInfo, FileStandardInfo. Do not follow or accept any reparse type.
                Demand ($api::GetFileInformationByHandleEx($h,9,$data,8))
                $flags=$marshal::ReadInt32($data)
                Demand (($flags -band 0x400) -eq 0 -and ((($flags -band 16) -ne 0) -eq $entry.Directory))
                Demand ($api::GetFileInformationByHandleEx($h,1,$data,24))
                Demand ($marshal::ReadByte($data,20) -eq 0)
                if (-not $entry.Directory) { Demand ($marshal::ReadInt32($data,16) -eq 1) }
            } finally { $marshal::FreeHGlobal($data) }
            $sd=$z
            try {
                Demand ($api::GetSecurityInfo($h,1,5,$z,$z,$z,$z,[ref]$sd) -eq 0 -and $sd -ne $z)
                $len=$api::GetSecurityDescriptorLength($sd)
                Demand ($len -gt 0 -and $len -le 1048576)
                $raw=[byte[]]::new($len)
                $marshal::Copy($sd,$raw,0,$len)
                $acl=[Security.AccessControl.RawSecurityDescriptor]::new($raw,0)
                Demand ($null -ne $acl.Owner -and $acl.Owner.Value -in $ownerAllowed -and
                    $null -ne $acl.DiscretionaryAcl -and ($acl.ControlFlags -band 4) -ne 0)
                foreach ($ace in $acl.DiscretionaryAcl) {
                    if (($ace.AceFlags -band 8) -ne 0) { continue }
                    if ($ace.AceType -eq [Security.AccessControl.AceType]::AccessDenied) { continue }
                    Demand ($ace.AceType -eq [Security.AccessControl.AceType]::AccessAllowed -and
                        $ace -is [Security.AccessControl.CommonAce] -and -not $ace.IsCallback)
                    # An existing pinned ancestor can allow unrelated child creation. DELETE,
                    # DELETE_CHILD, WRITE_DAC/OWNER, reparse/attribute or generic writes cannot be untrusted.
                    $danger=0x500D0150
                    if ($entry.Controlled) { $danger=$danger -bor 6 }
                    if (($ace.AccessMask -band $danger) -ne 0) { Demand ($ace.SecurityIdentifier.Value -in $entry.Writers) }
                }
            } finally { if ($sd -ne $z) { [void]$api::LocalFree($sd) } }
        }
        $entries=[Collections.Generic.List[object]]::new()
        function OpenChain([string]$file,[string]$base,[string[]]$publishers,[bool]$configuration,
            [bool]$directoryLeaf=$false,[bool]$allowAbsent=$false) {
            Demand ($file -cmatch '^[A-Za-z]:\\\\' -and $file -ceq [IO.Path]::GetFullPath($file))
            $volume=[IO.Path]::GetPathRoot($file)
            Demand ($api::GetDriveTypeW($volume) -eq 3)
            $paths=[Collections.Generic.List[string]]::new()
            $paths.Add($volume)
            $walk=$volume
            foreach ($part in $file.Substring(3).Split('\\')) {
                Demand ($part.Length -gt 0 -and $part.IndexOfAny([IO.Path]::GetInvalidFileNameChars()) -lt 0 -and
                    -not $part.EndsWith('.') -and
                    -not $part.EndsWith(' ') -and $part -notmatch '^(CON|PRN|AUX|NUL|COM[1-9]|LPT[1-9])(\\.|$)')
                $walk=[IO.Path]::Combine($walk,$part)
                $paths.Add($walk)
            }
            foreach ($path in $paths) {
                $dir=$directoryLeaf -or $path -cne $file
                $controlled=$path.Equals($base,[StringComparison]::OrdinalIgnoreCase) -or
                    $path.StartsWith(($base+'\\'),[StringComparison]::OrdinalIgnoreCase)
                $allowed=$machine
                if ($controlled -and -not $configuration) { $allowed=@($publishers)+@('S-1-5-18') }
                $owners=$allowed
                if (-not $dir -and -not $configuration) { $owners=$publishers }
                # READ_CONTROL + FILE_READ_ATTRIBUTES for directories, GENERIC_READ for files.
                $access=0x20080
                $share=3
                if (-not $dir) { $access=[uint32]2147483648; $share=1 }
                # The run directory is pre-provisioned. Deny share-write to other
                # directory writers while this recovery owns its publication slot.
                if ($directoryLeaf -and $path -ceq $file) { $access=0x200A3; $share=1 }
                # Only the final file may be absent, after all directories have been pinned.
                if ($allowAbsent -and -not $dir -and (TestVacant $path)) { return $null }
                $h=$api::CreateFileW($path,$access,$share,$z,3,0x02200000,$z)
                Demand ($null -ne $h -and -not $h.IsInvalid)
                $e=[pscustomobject]@{Handle=$h;Path=$path;Directory=$dir;Controlled=$controlled;Owners=$owners;Writers=$allowed}
                $entries.Add($e)
                CheckDescriptor $e
            }
            return $entries[$entries.Count-1]
        }
        function OpenReader($entry) {
            return [IO.FileStream]::new($entry.Handle,[IO.FileAccess]::Read)
        }
        function ReadBytes($stream,[int]$limit) {
            $size=$stream.Length
            Demand ($size -gt 0 -and $size -le $limit)
            $stream.Position=0
            $data=[byte[]]::new($size)
            $i=0
            while ($i -lt $size) {
                $n=$stream.Read($data,$i,($size-$i))
                Demand ($n -gt 0)
                $i+=$n
            }
            return ,$data
        }
        function EmptyBuffer([int]$size) {
            $p=$marshal::AllocHGlobal($size)
            $marshal::Copy([byte[]]::new($size),0,$p,$size)
            return $p
        }
        function CreateStagingFile($parent,[string]$leaf) {
            # OBJECT_ATTRIBUTES points at a counted relative UNICODE_STRING; RootDirectory
            # is the pinned directory handle. FILE_CREATE never opens an existing name.
            $width=[IntPtr]::Size
            Demand ($width -in @(4,8))
            $name=[Text.Encoding]::Unicode.GetBytes($leaf)
            $mem=EmptyBuffer (10*$width+$name.Length)
            try {
                $us=[IntPtr]::Add($mem,6*$width)
                $io=[IntPtr]::Add($mem,8*$width)
                $str=[IntPtr]::Add($mem,10*$width)
                $marshal::Copy($name,0,$str,$name.Length)
                $marshal::WriteInt16($us,0,[int16]$name.Length)
                $marshal::WriteInt16($us,2,[int16]$name.Length)
                $marshal::WriteIntPtr($us,$width,$str)
                $marshal::WriteInt32($mem,0,6*$width)
                $marshal::WriteIntPtr($mem,$width,$parent.Handle.DangerousGetHandle())
                $marshal::WriteIntPtr($mem,2*$width,$us)
                $marshal::WriteInt32($mem,3*$width,0x1040)
                $raw=$z
                # GENERIC_READ/WRITE, DELETE, SYNCHRONIZE. Exclusive sharing, FILE_CREATE,
                # non-directory, no reparse, synchronous write-through.
                Demand ($api::NtCreateFile([ref]$raw,[uint32]3222339584,$mem,$io,$z,0x80,0,2,0x200062,$z,0) -eq 0)
                return [Microsoft.Win32.SafeHandles.SafeFileHandle]::new($raw,$true)
            } finally { $marshal::FreeHGlobal($mem) }
        }
        function CommitName($h,$parent) {
            # NT FileRenameInformation. ReplaceIfExists remains zero. The target name is
            # relative to the same pinned run directory, on the same local volume.
            $width=[IntPtr]::Size
            $name=[Text.Encoding]::Unicode.GetBytes('receipt.json')
            $offset=2*$width+4
            $size=$offset+$name.Length
            $io=EmptyBuffer (2*$width+$size)
            try {
                $info=[IntPtr]::Add($io,2*$width)
                $marshal::WriteIntPtr($info,$width,$parent.Handle.DangerousGetHandle())
                $marshal::WriteInt32($info,2*$width,$name.Length)
                $marshal::Copy($name,0,[IntPtr]::Add($info,$offset),$name.Length)
                Demand ($api::NtSetInformationFile($h,$io,$info,$size,10) -eq 0)
            } finally { $marshal::FreeHGlobal($io) }
        }
        function TestVacant([string]$path) {
            try { [void][IO.File]::GetAttributes($path) } catch [IO.FileNotFoundException] { return $true }
            return $false
        }
        function DemandVacant([string]$path) { Demand (TestVacant $path) }
        function DemandBindings {
            foreach ($entry in $entries) { CheckDescriptor $entry }
            Demand ([Convert]::ToBase64String((ReadBytes $conf 16384)) -ceq [Convert]::ToBase64String($cfgBytes))
        }
        function PublishReceipt($parent,[byte[]]$payload) {
            Demand ($payload.Length -gt 0 -and $payload.Length -le 4194304)
            $text=([Text.UTF8Encoding]::new($false,$true)).GetString($payload)
            $doc=ConvertFrom-Json -InputObject $text
            Demand ($doc.runId -is [string] -and $doc.runId -ceq $id -and
                $doc.producerIdentity -is [string] -and $doc.producerIdentity -ceq $user)
            DemandBindings
            DemandVacant $record
            $leaf='.receipt-'+[Guid]::NewGuid().ToString('N')+'.tmp'
            $h=CreateStagingFile $parent $leaf
            $stage=[pscustomobject]@{Handle=$h;Path=[IO.Path]::Combine($parent.Path,$leaf);
                Directory=$false;Controlled=$true;Owners=@($publisher);Writers=@($publisher,'S-1-5-18')}
            $written=$false
            $out=$null
            try {
                CheckDescriptor $stage
                $out=[IO.FileStream]::new($h,[IO.FileAccess]::ReadWrite)
                $out.Write($payload,0,$payload.Length)
                $out.Flush($true)
                Demand ([Convert]::ToBase64String((ReadBytes $out 4194304)) -ceq [Convert]::ToBase64String($payload))
                DemandBindings
                CheckDescriptor $stage
                DemandVacant $record
                CommitName $h $parent
                $written=$true
                $stage.Path=$record
                CheckDescriptor $stage
            } finally {
                if (-not $written) {
                    # Only a still-named staging handle can be cleaned up. Never remove
                    # a published or uncertain receipt after loss of the result.
                    try {
                        CheckDescriptor $stage
                        $flag=EmptyBuffer 4
                        try {
                            $marshal::WriteByte($flag,1)
                            [void]$api::SetFileInformationByHandle($h,4,$flag,4)
                        } finally { $marshal::FreeHGlobal($flag) }
                    } catch { }
                }
                if ($null -ne $out) { $out.Dispose() }
                $h.Dispose()
            }
        }
        try {
            $kind=[Console]::ReadLine()
            $id=[Console]::ReadLine()
            Demand ([Console]::ReadLine() -ceq $user)
            Demand ($kind -cin @('approval','recovery','publish') -and $id -cmatch '^[A-Za-z0-9][A-Za-z0-9_-]{0,127}$')
            $publication=$kind -ceq 'publish'
            Demand ($user -cmatch '^S-1-5-21-(\\d+-){3}\\d+$' -or
                ($publication -and $user -cmatch '^S-1-5-80-(\\d+-){4}\\d+$'))
            foreach ($sid in $membership) { Demand ($sid -notin $machine) }
            $priv=& 'C:\\Windows\\System32\\whoami.exe' /priv /fo csv /nh
            Demand ($LASTEXITCODE -eq 0 -and @($priv).Count -gt 0)
            foreach ($line in $priv) {
                Demand ($line -cmatch '^"(Se[A-Za-z]+Privilege)",')
                Demand ($Matches[1] -cnotin @('SeBackupPrivilege','SeRestorePrivilege','SeTakeOwnershipPrivilege',
                    'SeDebugPrivilege','SeImpersonatePrivilege','SeAssignPrimaryTokenPrivilege','SeCreateTokenPrivilege',
                    'SeTcbPrivilege','SeLoadDriverPrivilege','SeRelabelPrivilege','SeManageVolumePrivilege'))
            }
            $configBase='C:\\Program Files\\FMS\\AuditRetention'
            $conf=OpenReader (OpenChain ($configBase+'\\providers.json') $configBase $machine $true)
            $cfgBytes=ReadBytes $conf 16384
            $cfg=([Text.UTF8Encoding]::new($false,$true)).GetString($cfgBytes) | ConvertFrom-Json
            $fields=@('approvalRoot','approvalPublisherSid','recoveryRoot','recoveryPublisherSid')
            Demand (@($cfg.PSObject.Properties).Count -eq 4)
            foreach ($f in $fields) {
                Demand ($f -cin @($cfg.PSObject.Properties.Name) -and $cfg.$f -is [string] -and $cfg.$f.Length -gt 0)
            }
            $binding=$kind
            if ($publication) { $binding='recovery' }
            foreach ($candidate in @($cfg.approvalPublisherSid,$cfg.recoveryPublisherSid)) {
                Demand (([Security.Principal.SecurityIdentifier]::new($candidate)).Value -ceq $candidate -and
                    ($candidate -cmatch '^S-1-5-21-(\\d+-){3}\\d+$' -or $candidate -cmatch '^S-1-5-80-(\\d+-){4}\\d+$'))
            }
            $publisher=$cfg.($binding+'PublisherSid')
            if ($publication) { Demand ($user -ceq $publisher -and $cfg.approvalPublisherSid -notin $membership) }
            else { Demand ($publisher -notin $membership) }
            $base=$cfg.($binding+'Root')
            Demand ($base.Length -gt 3 -and -not $base.EndsWith('\\'))
            if ($kind -ceq 'approval') { $record=$base+'\\approvals\\'+$id+'.json' }
            else { $record=$base+'\\recovery\\'+$id+'\\receipt.json' }
            $entry=OpenChain $record $base @($publisher) $false $false $publication
            $canPublish=$null -eq $entry
            $stream=$null
            if ($canPublish) {
                Demand ($publication)
                $directory=OpenChain ([IO.Path]::GetDirectoryName($record)) $base @($publisher) $false $true
                DemandVacant $record
                $encoded='ABSENT'
            } else {
                $stream=OpenReader $entry
                $encoded=[Convert]::ToBase64String((ReadBytes $stream 4194304))
            }
            [Console]::WriteLine($publisher)
            [Console]::WriteLine($encoded)
            [Console]::Out.Flush()
            $published=$false
            while ($null -ne ($command=[Console]::ReadLine())) {
                if ($command -ceq 'PUBLISH' -and $canPublish -and -not $published) {
                    $line=[Console]::ReadLine()
                    Demand ($null -ne $line -and $line.Length -le 5592408)
                    PublishReceipt $directory ([Convert]::FromBase64String($line))
                    $published=$true
                    [Console]::WriteLine('PUBLISHED')
                } else {
                    Demand ($command -ceq 'VERIFY')
                    DemandBindings
                    if ($null -ne $stream) { Demand ([Convert]::ToBase64String((ReadBytes $stream 4194304)) -ceq $encoded) }
                    elseif (-not $published) { DemandVacant $record }
                    [Console]::WriteLine('OK')
                }
                [Console]::Out.Flush()
            }
        } catch { exit 1 } finally {
            foreach ($entry in $entries) { $entry.Handle.Dispose() }
        }
        """;
}
