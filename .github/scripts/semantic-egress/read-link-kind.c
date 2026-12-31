/* Read-only Linux RTM_GETLINK evidence collector. No packet/route mutation.
 * Only sends one request (GETLINK|REQUEST|DUMP) to kernel netlink port 0.
 * Responses may of course be RTM_NEWLINK. Fail closed on partial evidence.
 */
#include <errno.h>
#include <linux/if.h>
#include <linux/if_link.h>
#include <linux/netlink.h>
#include <linux/rtnetlink.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/time.h>
#include <unistd.h>
#define PROBE_MAX_LINKS 64
#define MAX_DUMP 1048576
struct row {
    char name[IFNAMSIZ], kind[32];
    unsigned index, flags, master, link;
    int netns_ref;
};
static struct row rows[PROBE_MAX_LINKS];
static size_t nrows;
static int safe_attr_text(const struct rtattr *a, char *to, size_t cap) {
    size_t n = RTA_PAYLOAD(a);
    const unsigned char *p = RTA_DATA(a);
    if (!n || n > cap || p[n-1] || memchr(p, 0, n-1)) return 0;
    for (size_t i=0; i+1<n; ++i) {
        unsigned char c=p[i];
        if (!((c>='a' && c<='z') || (c>='A'&&c<='Z') ||
              (c>='0'&&c<='9') || c=='_' || c=='-' || c=='.' || c==':')) return 0;
    }
    memcpy(to,p,n);
    return n>1;
}
static int read_u32(const struct rtattr *a, unsigned *to) {
    uint32_t x;
    if (RTA_PAYLOAD(a)!=sizeof(x)) return 0;
    memcpy(&x,RTA_DATA(a),sizeof(x)); *to=x; return 1;
}
static int parse_link(const struct nlmsghdr *h) {
    if (h->nlmsg_len < NLMSG_LENGTH(sizeof(struct ifinfomsg)) || nrows>=PROBE_MAX_LINKS) return 0;
    struct ifinfomsg *m=NLMSG_DATA(h);
    struct row *r=&rows[nrows];
    unsigned seen=0;
    if (m->ifi_index<=0) return 0;
    r->index=m->ifi_index; r->flags=m->ifi_flags;
    int len=IFLA_PAYLOAD(h);
    struct rtattr *a=IFLA_RTA(m);
    for (;RTA_OK(a,len);a=RTA_NEXT(a,len)) {
        unsigned bit=0;
        switch (a->rta_type & NLA_TYPE_MASK) {
        case IFLA_IFNAME: bit=1; if (!safe_attr_text(a,r->name,sizeof(r->name))) return 0; break;
        case IFLA_MASTER: bit=2; if (!read_u32(a,&r->master)) return 0; break;
        case IFLA_LINK: bit=4; if (!read_u32(a,&r->link)) return 0; break;
        case IFLA_LINK_NETNSID: bit=8; r->netns_ref=1; break;
        case IFLA_LINKINFO: {
            bit=16; int ilen=RTA_PAYLOAD(a), seen_kind=0;
            struct rtattr *b=RTA_DATA(a);
            for (;RTA_OK(b,ilen);b=RTA_NEXT(b,ilen))
                if ((b->rta_type & NLA_TYPE_MASK)==IFLA_INFO_KIND) {
                    if (seen_kind++ || !safe_attr_text(b,r->kind,sizeof(r->kind))) return 0;
                }
            if (ilen) return 0;
            break;
        }
        default: break;
        }
        if (bit) { if (seen&bit) return 0; seen|=bit; }
    }
    if (len || !(seen&1)) return 0;
    for (size_t i=0;i<nrows;i++)
        if (rows[i].index==r->index || !strcmp(rows[i].name,r->name)) return 0;
    ++nrows; return 1;
}
int main(int argc,char **argv) {
    (void)argv;
    if(argc!=1) return 2;
    int fd=socket(AF_NETLINK,SOCK_RAW|SOCK_CLOEXEC,NETLINK_ROUTE);
    if(fd<0) {perror("netlink socket"); return 1;}
    int rc=1;
    struct timeval tv={.tv_sec=2,.tv_usec=0};
    struct sockaddr_nl self={.nl_family=AF_NETLINK}, kernel={.nl_family=AF_NETLINK};
    if(setsockopt(fd,SOL_SOCKET,SO_RCVTIMEO,&tv,sizeof(tv)) ||
       bind(fd,(struct sockaddr *)&self,sizeof(self))) goto done;
    socklen_t sl=sizeof(self);
    if(getsockname(fd,(struct sockaddr *)&self,&sl) || sl!=sizeof(self) ||
       self.nl_family!=AF_NETLINK || !self.nl_pid || self.nl_groups) goto done;
    struct {struct nlmsghdr h; struct ifinfomsg m;} req;
    memset(&req,0,sizeof(req));
    req.h.nlmsg_len=NLMSG_LENGTH(sizeof(req.m));
    req.h.nlmsg_type=RTM_GETLINK;
    req.h.nlmsg_flags=NLM_F_REQUEST|NLM_F_DUMP;
    req.h.nlmsg_seq=1; req.h.nlmsg_pid=self.nl_pid;
    req.m.ifi_family=AF_UNSPEC;
    if(sendto(fd,&req,req.h.nlmsg_len,0,(struct sockaddr *)&kernel,sizeof(kernel)) != (ssize_t)req.h.nlmsg_len) goto done;
    size_t total=0; int finished=0;
    while (!finished) {
        _Alignas(struct nlmsghdr) unsigned char buf[65536];
        struct sockaddr_nl sender;
        struct iovec iov={.iov_base=buf,.iov_len=sizeof(buf)};
        struct msghdr msg={.msg_name=&sender,.msg_namelen=sizeof(sender),.msg_iov=&iov,.msg_iovlen=1};
        ssize_t n=recvmsg(fd,&msg,0);
        if(n<=0 || msg.msg_namelen!=sizeof(sender) || sender.nl_family!=AF_NETLINK ||
           sender.nl_pid || sender.nl_groups || (msg.msg_flags&(MSG_TRUNC|MSG_CTRUNC))) goto done;
        total+=(size_t)n;
        if(total>MAX_DUMP) goto done;
        int len=(int)n;
        for(struct nlmsghdr *h=(struct nlmsghdr *)buf;NLMSG_OK(h,len);h=NLMSG_NEXT(h,len)) {
            if(finished || h->nlmsg_seq!=1 ||
               (h->nlmsg_pid!=0 && h->nlmsg_pid!=self.nl_pid) ||
               (h->nlmsg_flags&NLM_F_DUMP_INTR)) goto done;
            if(h->nlmsg_type==NLMSG_DONE) {
                int code=0;
                if (h->nlmsg_len>NLMSG_HDRLEN) {
                    if(h->nlmsg_len<NLMSG_LENGTH(sizeof(code))) goto done;
                    memcpy(&code,NLMSG_DATA(h),sizeof(code));
                    if(code) goto done;
                }
                finished=1;
            } else if(h->nlmsg_type==RTM_NEWLINK) {
                if(!parse_link(h)) goto done;
            } else goto done;
        }
        if(len) goto done;
    }
    if(!nrows) goto done;
    /* No output on incomplete/unknown dump. All names bounded/sanitized. */
    puts("RTM_GETLINK_COMPLETE_V1");
    for(size_t i=0;i<nrows;i++) {
        struct row *r=&rows[i];
        printf("%u\t%s\t%s\t%u\t%u\t%u\t%d\n",r->index,r->name,
          r->kind[0]?r->kind:"-",r->flags,r->master,r->link,r->netns_ref);
    }
    rc=fflush(stdout)==0?0:1;
done:
    close(fd);
    if(rc) fputs("HOLD_LINK_DUMP_INCOMPLETE\n",stderr);
    return rc;
}
